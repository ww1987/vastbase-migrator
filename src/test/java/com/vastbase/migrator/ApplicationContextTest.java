package com.vastbase.migrator;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(ApplicationContextTest.ThrowerConfig.class)
class ApplicationContextTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void contextLoads() {
    }

    @Test
    void pingReturnsUnifiedResponse() {
        ResponseEntity<Map> resp = restTemplate.getForEntity("/api/ping", Map.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).isEqualTo(0);
        assertThat(resp.getBody().get("message")).isEqualTo("ok");
        assertThat(resp.getBody()).containsKey("data");
    }

    @Test
    void uncaughtExceptionReturnsUnifiedErrorBodyWithHttp200() {
        ResponseEntity<Map> resp = restTemplate.getForEntity("/api/test/boom", Map.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isNotNull();
        assertThat(((Number) resp.getBody().get("code")).intValue()).isNotEqualTo(0);
        String message = (String) resp.getBody().get("message");
        assertThat(message).isNotBlank();
    }

    @TestConfiguration
    static class ThrowerConfig {
        @RestController
        static class BoomController {
            @GetMapping("/api/test/boom")
            public String boom() {
                throw new IllegalStateException("boom-for-test");
            }
        }
    }
}
