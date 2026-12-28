package com.qirsh.config;

import java.util.Base64;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.qirsh.util.SecretBox;

@Configuration
@EnableConfigurationProperties(TwoStepConfig.TwoStepProperties.class)
public class TwoStepConfig {

    private static final Logger log = LoggerFactory.getLogger(TwoStepConfig.class);

    @ConfigurationProperties("app.two-step")
    public record TwoStepProperties(String key) {
    }

    /** Without a key it stays closed. A random one would lock everyone with two-step login out on the next start. */
    @Bean
    SecretBox twoStepSecrets(TwoStepProperties properties) {
        if (properties.key() == null || properties.key().isBlank()) {
            log.warn("TWO_STEP_KEY is not set, so nobody can turn on two-step login, and whoever has it can't log in.");
            return new SecretBox(null);
        }
        byte[] key = Base64.getDecoder().decode(properties.key());
        if (key.length != SecretBox.KEY_BYTES) {
            throw new IllegalStateException("TWO_STEP_KEY must be exactly 32 bytes, in Base64.");
        }
        return new SecretBox(key);
    }
}
