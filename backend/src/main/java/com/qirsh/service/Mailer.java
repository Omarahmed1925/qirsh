package com.qirsh.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.mail.MailException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.stereotype.Component;

import com.qirsh.model.Language;
import com.qirsh.service.Mailer.AppMailProperties;
import com.qirsh.util.Words;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

/** The emails we send. Their text never goes to the log, because a link is enough to open an account. */
@Component
@EnableConfigurationProperties(AppMailProperties.class)
public class Mailer {

    private static final int MAX_PORT = 65_535;

    private static final Set<String> THIS_COMPUTER = Set.of("127.0.0.1", "localhost", "::1");

    /** What a mail server's answer starts with when it refuses something, such as 550. */
    private static final Pattern REPLY_CODE = Pattern.compile("[45]\\d\\d\\b");

    @ConfigurationProperties("app.mail")
    record AppMailProperties(String from, String appUrl) {
    }

    private final MailSender sender;
    private final AppMailProperties properties;

    Mailer(MailSender sender, MailProperties smtp, AppMailProperties properties) {
        boolean encrypted = Boolean.parseBoolean(smtp.getProperties().get("mail.smtp.starttls.required"));
        if (!encrypted && !THIS_COMPUTER.contains(smtp.getHost())) {
            throw new IllegalStateException("Emails to " + smtp.getHost() + " must be encrypted. The 'local' "
                    + "profile turns that off, and is only for a mail server on this computer.");
        }
        String problem = problemWithAppUrl(properties.appUrl());
        if (problem != null) {
            // Without the value, because it could hold a password.
            throw new IllegalStateException("APP_URL " + problem
                    + " Set it to the address people open the app at, such as https://your-domain");
        }
        this.sender = sender;
        this.properties = properties;
    }

    /**
     * What to fix, or null if it is only https://, a host and maybe a port. A link is enough to open an account, so
     * one that travels unencrypted or doesn't work must not be sent.
     */
    private static String problemWithAppUrl(String appUrl) {
        if (appUrl == null || appUrl.isBlank()) {
            return "is missing.";
        }
        URI url;
        try {
            url = new URI(appUrl).parseServerAuthority();
        } catch (URISyntaxException e) {
            // Its message holds the value, so it isn't passed on.
            return "isn't a web address.";
        }
        boolean https = "https".equals(url.getScheme());
        if (!https && !"http".equals(url.getScheme())) {
            return "must begin with https://.";
        }
        if (url.getHost() == null) {
            return "has no host.";
        }
        String hostAndPort = url.getScheme() + "://" + url.getHost() + (url.getPort() == -1 ? "" : ":" + url.getPort());
        if (appUrl.equals(hostAndPort + "/")) {
            return "ends with a slash, which breaks the links. Remove the slash at the end.";
        }
        if (!appUrl.equals(hostAndPort) || url.getPort() == 0 || url.getPort() > MAX_PORT) {
            return "must be only https://, a host and maybe a port, with nothing before or after them.";
        }
        if (!https && !THIS_COMPUTER.contains(url.getHost().replaceAll("[\\[\\]]", ""))) {
            return "must begin with https://. Plain http:// is only for this computer.";
        }
        return null;
    }

    void sendLink(String to, String token, Language language) {
        // After the #, so browsers don't send the token to any server and it stays out of access logs.
        send(to, language, Words.of("Open your Qirsh wallet", "افتح محفظتك في قرش"), Words.of("""
                Open this link to choose a password and open your wallet:

                %s/#verify=%s

                The link works for 24 hours, and only once.

                If you didn't ask for this, ignore this email.
                """, """
                افتح هذا الرابط لاختيار كلمة مرور وفتح محفظتك:

                %s/#verify=%s

                يعمل الرابط لمدة 24 ساعة، ولمرة واحدة فقط.

                إذا لم تطلب هذا، فتجاهل هذه الرسالة.
                """).with(properties.appUrl(), token));
    }

    /** For an address that has a wallet, whether its owner forgot the password or that they have one. */
    void sendNewPasswordLink(String to, String token, Language language) {
        send(to, language, Words.of("Get back into your Qirsh wallet", "العودة إلى محفظتك في قرش"), Words.of("""
                You already have a wallet. If you know your password, log in:

                %1$s

                If you forgot it, open this link to choose a new one:

                %1$s/#verify=%2$s

                The link works for 24 hours, and only once. A new password logs you out everywhere else.

                If you didn't ask for this, ignore this email. Nothing about your account has changed.
                """, """
                لديك محفظة بالفعل. إذا كنت تعرف كلمة مرورك، فسجّل الدخول:

                %1$s

                إذا نسيتها، فافتح هذا الرابط لاختيار كلمة جديدة:

                %1$s/#verify=%2$s

                يعمل الرابط لمدة 24 ساعة، ولمرة واحدة فقط. كلمة المرور الجديدة تنهي تسجيل دخولك في كل مكان آخر.

                إذا لم تطلب هذا، فتجاهل هذه الرسالة. لم يتغير شيء في حسابك.
                """).with(properties.appUrl(), token));
    }

    /** An email from {@link Notices}. */
    void sendNotice(String to, String subject, String text) {
        send(to, subject, text);
    }

    /** Where people open the app, for the text of a notice. */
    String appUrl() {
        return properties.appUrl();
    }

    /**
     * What went wrong, for the log: the kind of error, and the mail server's reply code if it gave one. Never the
     * message, because mail servers repeat the address and even the text in it.
     */
    static String describe(MailException e) {
        Throwable cause = e instanceof MailSendException failed && failed.getMessageExceptions().length > 0
                ? failed.getMessageExceptions()[0] : e.getCause();
        var description = new StringBuilder(e.getClass().getSimpleName());
        for (; cause != null; cause = cause.getCause()) {
            description.append(", ").append(cause.getClass().getSimpleName());
            Matcher reply = REPLY_CODE.matcher(String.valueOf(cause.getMessage()));
            if (reply.lookingAt()) {
                description.append(' ').append(reply.group());
            }
        }
        return description.toString();
    }

    private void send(String to, Language language, Words subject, Words text) {
        send(to, subject.in(language), text.in(language));
    }

    private void send(String to, String subject, String text) {
        requireSameAddress(to);
        var message = new SimpleMailMessage();
        message.setFrom(properties.from());
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        sender.send(message);
    }

    /** The mail library parses the address again. If it reads anything but this one address, nothing is sent. */
    private static void requireSameAddress(String address) {
        try {
            InternetAddress[] parsed = InternetAddress.parse(address);
            if (parsed.length == 1 && address.equals(parsed[0].getAddress()) && address.equals(parsed[0].toString())) {
                return;
            }
        } catch (AddressException e) {
            // Its message holds the address, so it isn't passed on.
        }
        throw new MailParseException("The mail library reads this address differently");
    }
}
