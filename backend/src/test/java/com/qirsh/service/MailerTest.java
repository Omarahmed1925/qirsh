package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

import com.qirsh.model.Language;
import com.qirsh.PlainMailServer;
import com.qirsh.service.Mailer.AppMailProperties;

/** Starts only the mail part of the application, with the real application.yml. */
class MailerTest {

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration.class))
            .withUserConfiguration(Mailer.class);

    @Test
    void aRealMailHostWorksWithTheDefaults() {
        app.withPropertyValues("APP_URL=https://qirsh.example", "MAIL_HOST=smtp.example.com")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = { "smtp.example.com", "10.0.0.5", "localhost.example.com" })
    void theLocalProfileRefusesToStartWithARealMailHost(String host) {
        app.withPropertyValues("spring.profiles.active=local", "MAIL_HOST=" + host).run(context ->
                assertThatThrownBy(() -> context.getBean(Mailer.class)).rootCause()
                        .hasMessageContaining("Emails to " + host + " must be encrypted"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", " " })
    void refusesToStartWithoutAnAppUrl(String url) {
        withAppUrl(url).run(context -> assertRefused(context, "APP_URL is missing"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "https://qirsh.example", "https://qirsh.example:8443", "http://localhost:5173",
            "http://127.0.0.1:5173", "http://[::1]:5173" })
    void startsWithAGoodAppUrl(String url) {
        withAppUrl(url).run(context -> assertThat(context).hasNotFailed());
    }

    /** Plain http would send the page and the login unencrypted. */
    @ParameterizedTest
    @ValueSource(strings = { "http://qirsh.example", "http://192.168.1.5", "http://localhost.qirsh.example" })
    void refusesPlainHttpToAnotherComputer(String url) {
        withAppUrl(url).run(context -> assertRefused(context, "only for this computer", url));
        withAppUrl(url).withPropertyValues("spring.profiles.active=local")
                .run(context -> assertRefused(context, "only for this computer", url));
    }

    @Test
    void asksToRemoveASlashAtTheEnd() {
        withAppUrl("https://qirsh.example/")
                .run(context -> assertRefused(context, "Remove the slash at the end", "https://qirsh.example/"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "https://qirsh.example/app", "https://qirsh.example//", "https://qirsh.example/?",
            "https://qirsh.example?a=b", "https://qirsh.example?", "https://qirsh.example#top",
            "https://qirsh.example#", "https://omar@qirsh.example", "https://omar:s3cret@qirsh.example",
            "https://omar:s3/cret@qirsh.example", "https://@qirsh.example", "https://qirsh .example",
            "https://qirsh.example ", " https://qirsh.example", "qirsh.example", "qirsh.example:8443",
            "//qirsh.example", "https:qirsh.example", "https:///app", "https://:8443", "ftp://qirsh.example",
            "mailto:omar@qirsh.example", "https://qirsh.example:", "https://qirsh.example:0",
            "https://qirsh.example:65536", "https://qirsh.example:99999999999" })
    void refusesAnythingButAHostAndPort(String url) {
        withAppUrl(url).run(context -> assertRefused(context, "APP_URL ", url, "cret"));
    }

    /** Not withPropertyValues, because that trims the value. */
    private ApplicationContextRunner withAppUrl(String url) {
        return url == null ? app : app.withInitializer(context -> context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test", Map.of("APP_URL", url))));
    }

    /** Looks at the whole error, as it goes to the log: the refused value could hold a password. */
    private static void assertRefused(AssertableApplicationContext context, String why, String... secrets) {
        assertThat(context).hasFailed();
        assertThat(context.getStartupFailure()).rootCause().hasMessageContaining(why)
                .hasMessageContaining("https://your-domain");
        for (String secret : secrets) {
            assertThat(Throwables.getStackTrace(context.getStartupFailure())).doesNotContain(secret);
        }
    }

    /** Registration refuses these before they get here. This is the last check, next to the mail library. */
    @ParameterizedTest
    @ValueSource(strings = { "one@test.example,two@test.example", "Omar <omar@test.example>", "omar@test.example (home)",
            "one@test.example\r\nBcc: two@test.example", " omar@test.example", "" })
    void sendsNothingToAnAddressTheMailLibraryReadsDifferently(String address) {
        List<SimpleMailMessage> sent = new ArrayList<>();
        var mailer = new Mailer(new MailSender() {
            @Override
            public void send(SimpleMailMessage... messages) {
                sent.addAll(List.of(messages));
            }
        }, encryptedMail(), new AppMailProperties("Qirsh <no-reply@test.example>", "http://localhost:5173"));

        assertThatThrownBy(() -> mailer.sendLink(address, "abc", Language.EN)).isInstanceOf(MailParseException.class);
        assertThatThrownBy(() -> mailer.sendNewPasswordLink(address, "abc", Language.EN)).isInstanceOf(MailParseException.class);
        assertThat(sent).isEmpty();

        mailer.sendLink("omar@test.example", "abc", Language.EN);
        assertThat(sent).hasSize(1);
    }

    private static MailProperties encryptedMail() {
        var properties = new MailProperties();
        properties.getProperties().put("mail.smtp.starttls.required", "true");
        return properties;
    }

    @Test
    @Timeout(30)
    void theLocalProfileSendsToAMailServerOnThisComputer() throws Exception {
        try (var server = new PlainMailServer()) {
            app.withPropertyValues("spring.profiles.active=local", "MAIL_PORT=" + server.port())
                    .run(context -> context.getBean(Mailer.class).sendLink("you@test.example", "abc", Language.EN));
            assertThat(server.received()).contains("http://localhost:5173/#verify=abc");
        }
    }
}
