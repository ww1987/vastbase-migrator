package com.vastbase.migrator.config;

import com.vastbase.migrator.infra.crypto.AesGcmCipher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Paths;

@Configuration
public class CryptoConfig {

    @Bean
    public AesGcmCipher aesGcmCipher() {
        return new AesGcmCipher(Paths.get("data/.secret.key"));
    }
}
