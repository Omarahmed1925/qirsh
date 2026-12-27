package com.qirsh.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ReviewConfig.ReviewLimits.class)
public class ReviewConfig {

    /** A payment that goes above one of these waits for an admin. Both are whole piasters. */
    @ConfigurationProperties("app.review")
    public record ReviewLimits(long newRecipientLimit, long dailyLimit) {

        public ReviewLimits {
            requirePositive("REVIEW_NEW_RECIPIENT_LIMIT", newRecipientLimit);
            requirePositive("REVIEW_DAILY_LIMIT", dailyLimit);
        }

        private static void requirePositive(String name, long limit) {
            if (limit < 1) {
                throw new IllegalStateException(name + " must be more than zero, in whole piasters.");
            }
        }
    }
}
