package com.qirsh.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.qirsh.config.ReviewConfig.ReviewLimits;

/** Starts only the settings, with the real application.yml. */
class ReviewConfigTest {

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(ReviewConfig.class);

    @Test
    void theLimitsHaveDefaultsAndCanBeSet() {
        app.run(context -> assertThat(context.getBean(ReviewLimits.class))
                .isEqualTo(new ReviewLimits(500_000, 2_000_000, 10, 100)));
        app.withPropertyValues("REVIEW_NEW_RECIPIENT_LIMIT=1", "REVIEW_DAILY_LIMIT=7000000000")
                .run(context -> assertThat(context.getBean(ReviewLimits.class))
                        .isEqualTo(new ReviewLimits(1, 7_000_000_000L, 10, 100)));
    }

    @ParameterizedTest
    @ValueSource(strings = { "REVIEW_NEW_RECIPIENT_LIMIT=0", "REVIEW_NEW_RECIPIENT_LIMIT=-1", "REVIEW_DAILY_LIMIT=0",
            "REVIEW_DAILY_LIMIT=-2000000" })
    void refusesToStartWithALimitThatIsntPositive(String setting) {
        app.withPropertyValues(setting).run(context -> assertThat(context).getFailure().rootCause()
                .hasMessage(setting.split("=")[0] + " must be more than zero, in whole piasters."));
    }

    @ParameterizedTest
    @ValueSource(strings = { "REVIEW_NEW_RECIPIENT_LIMIT=5,000 EGP", "REVIEW_NEW_RECIPIENT_LIMIT=5000.00",
            "REVIEW_DAILY_LIMIT=none", "REVIEW_DAILY_LIMIT=" })
    void refusesToStartWithALimitThatIsntAWholeNumber(String setting) {
        app.withPropertyValues(setting).run(context -> assertThat(context).hasFailed());
    }
}
