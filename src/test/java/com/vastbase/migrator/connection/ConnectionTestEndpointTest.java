package com.vastbase.migrator.connection;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ConnectionTestEndpointTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void testEndpointReports1001ForUnreachableHost() throws Exception {
        mvc.perform(post("/api/connections/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"host":"127.0.0.1","port":1,"database":"appdb",
                                 "username":"u","password":"p"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1001))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }
}
