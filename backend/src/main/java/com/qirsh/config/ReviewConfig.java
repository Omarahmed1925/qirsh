package com.qirsh.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ReviewConfig.ReviewLimits.class)
public class ReviewConfig {

    /**
     * A payment that goes above one of the first two waits for an admin. Both are whole piasters. One above the last two,
     * which count payments, is refused.
     */
    @ConfigurationProperties("app.review")
    public record ReviewLimits(long newRecipientLimit, long dailyLimit, int mostPerMinute, int mostPerDay) {

        public ReviewLimits {
            requirePositive("REVIEW_NEW_RECIPIENT_LIMIT", newRecipientLimit);
            requirePositive("REVIEW_DAILY_LIMIT", dailyLimit);
            if (mostPerMinute < 1 || mostPerDay < 1) {
                throw new IllegalStateException("app.review.most-per-minute and most-per-day must be at least 1.");
            }
        }

        private static void requirePositive(String name, long limit) {
            if (limit < 1) {
                throw new IllegalStateException(name + " must be more than zero, in whole piasters.");
            }
        }
    }
}
