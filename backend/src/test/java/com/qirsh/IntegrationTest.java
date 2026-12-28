package com.qirsh;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/** The whole application on a real PostgreSQL. All test classes share one context and one container. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "APP_URL=http://localhost:5173",
        "app.two-step.key=b25seSBmb3IgYSBkZXZlbG9wZXIncyBjb21wdXRlciE=",
        // The tests run these themselves.
        "app.notices.send-every=1h", "app.scheduled-payments.pay-every=1h", "app.review.tell-admins-every=1h",
        // Above what the tests about many payments at once need.
        "app.review.most-per-minute=150", "app.review.most-per-day=155",
        // All tests together email more addresses than normal, and then every place gets fewer. EmailLimitTest covers that.
        "app.mail.expected-per-hour-everywhere=1000000" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
public @interface IntegrationTest {
}
