package com.qirsh.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

import com.qirsh.PlainMailServer;
import com.qirsh.auth.Mailer.AppMailProperties;

/** Starts only the mail part of the application, with the real application.yml. */
class MailerTest {

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration.class))
            .withUserConfiguration(Mailer.class);

    @Test
    void aRealMailHostWorksWithTheDefaults() {
        app.withPropertyValues("MAIL_HOST=smtp.example.com").run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = { "smtp.example.com", "10.0.0.5", "localhost.example.com" })
    void theLocalProfileRefusesToStartWithARealMailHost(String host) {
        app.withPropertyValues("spring.profiles.active=local", "MAIL_HOST=" + host).run(context ->
                assertThatThrownBy(() -> context.getBean(Mailer.class)).rootCause()
                        .hasMessageContaining("Emails to " + host + " must be encrypted"));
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

        assertThatThrownBy(() -> mailer.sendLink(address, "abc")).isInstanceOf(MailParseException.class);
        assertThatThrownBy(() -> mailer.sendAlreadyHasWallet(address)).isInstanceOf(MailParseException.class);
        assertThat(sent).isEmpty();

        mailer.sendLink("omar@test.example", "abc");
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
                    .run(context -> context.getBean(Mailer.class).sendLink("you@test.example", "abc"));
            assertThat(server.received()).contains("http://localhost:5173/#verify=abc");
        }
    }
}
