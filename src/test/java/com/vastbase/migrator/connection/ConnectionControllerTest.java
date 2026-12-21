package com.vastbase.migrator.connection;

import com.vastbase.migrator.infra.crypto.AesGcmCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ConnectionControllerTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AesGcmCipher cipher;

    @BeforeEach
    void cleanUp() {
        jdbc.update("DELETE FROM db_connection");
    }

    private String connJson(String name, String password) {
        return """
                {"name":"%s","role":"SOURCE","host":"127.0.0.1","port":5432,
                 "database":"appdb","schema":"public","username":"app","password":"%s"}"""
                .formatted(name, password);
    }

    private long create(String name, String password) throws Exception {
        String body = mvc.perform(post("/api/connections")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(connJson(name, password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data.id")).longValue();
    }

    @Test
    void postEncryptsPasswordBeforeStore() throws Exception {
        long id = create("源库-生产", "plain-secret-123");

        String stored = jdbc.queryForObject(
                "SELECT password_cipher FROM db_connection WHERE id = ?", String.class, id);
        assertThat(stored).isNotEqualTo("plain-secret-123");
        assertThat(cipher.decrypt(stored)).isEqualTo("plain-secret-123");
    }

    @Test
    void listHidesPasswordAndShowsHasPasswordFlag() throws Exception {
        create("源库-A", "pwd-a");

        mvc.perform(get("/api/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].hasPassword").value(true))
                .andExpect(jsonPath("$.data[0].name").value("源库-A"))
                .andExpect(jsonPath("$.data[0].password").doesNotExist())
                .andExpect(jsonPath("$.data[0].passwordCipher").doesNotExist());
    }

    @Test
    void putWithoutPasswordKeepsCipherAndPutWithPasswordUpdatesIt() throws Exception {
        long id = create("目标库", "old-pwd");
        String cipherBefore = jdbc.queryForObject(
                "SELECT password_cipher FROM db_connection WHERE id = ?", String.class, id);

        mvc.perform(put("/api/connections/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"目标库","role":"TARGET","host":"10.0.0.5","port":5433,
                                 "database":"appdb","schema":"public","username":"app","password":""}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        String host = jdbc.queryForObject("SELECT host FROM db_connection WHERE id = ?", String.class, id);
        String cipherAfter = jdbc.queryForObject(
                "SELECT password_cipher FROM db_connection WHERE id = ?", String.class, id);
        assertThat(host).isEqualTo("10.0.0.5");
        assertThat(cipherAfter).isEqualTo(cipherBefore);

        mvc.perform(put("/api/connections/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"目标库","role":"TARGET","host":"10.0.0.5","port":5433,
                                 "database":"appdb","schema":"public","username":"app","password":"new-pwd"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        String cipherUpdated = jdbc.queryForObject(
                "SELECT password_cipher FROM db_connection WHERE id = ?", String.class, id);
        assertThat(cipherUpdated).isNotEqualTo(cipherBefore);
        assertThat(cipher.decrypt(cipherUpdated)).isEqualTo("new-pwd");
    }

    @Test
    void deleteRemovesConnectionAndUnknownIdFails() throws Exception {
        long id = create("待删除", "pwd");

        mvc.perform(delete("/api/connections/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM db_connection WHERE id = ?", Integer.class, id);
        assertThat(count).isZero();

        mvc.perform(delete("/api/connections/999999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void duplicateNameRejected() throws Exception {
        create("重复名", "pwd1");

        mvc.perform(post("/api/connections")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(connJson("重复名", "pwd2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("已存在")));
    }
}
