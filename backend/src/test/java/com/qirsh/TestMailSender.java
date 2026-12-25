package com.qirsh;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

/**
 * Keeps emails instead of sending them. {@link #sendThrough} makes it really connect, with the timeouts from
 * application.yml, to a mail server that a test has broken.
 */
public class TestMailSender extends JavaMailSenderImpl {

    public record Email(String to, String subject, String text) {

        private static final Pattern TOKEN = Pattern.compile("#verify=(\\S+)");

        /** The link's token, or null if there is no link in this email. */
        public String token() {
            Matcher link = TOKEN.matcher(text);
            return link.find() ? link.group(1) : null;
        }
    }

    private final List<Email> sent = new CopyOnWriteArrayList<>();
    private volatile boolean reallyConnect;

    TestMailSender(MailProperties properties) {
        getJavaMailProperties().putAll(properties.getProperties());
    }

    public int count() {
        return sent.size();
    }

    public List<Email> sentTo(String address) {
        return sent.stream().filter(e -> e.to().equals(address)).toList();
    }

    public void sendThrough(String host, int port) {
        setHost(host);
        setPort(port);
        reallyConnect = true;
    }

    /** Like {@link #sendThrough}, but allows a server without encryption, as the 'local' profile does. */
    public void sendUnencryptedThrough(int port) {
        requireEncryption(false);
        sendThrough("127.0.0.1", port);
    }

    private void requireEncryption(boolean required) {
        var properties = new Properties();
        properties.putAll(getJavaMailProperties());
        properties.setProperty("mail.smtp.starttls.required", String.valueOf(required));
        setJavaMailProperties(properties);
    }

    public void keepEmails() {
        requireEncryption(true);
        reallyConnect = false;
    }

    @Override
    protected void doSend(MimeMessage[] messages, Object[] originals) {
        if (reallyConnect) {
            super.doSend(messages, originals);
            return;
        }
        for (MimeMessage message : messages) {
            try {
                Arrays.stream(message.getAllRecipients()).forEach(to -> sent.add(read(message, to.toString())));
            } catch (MessagingException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static Email read(MimeMessage message, String to) {
        try {
            return new Email(to, message.getSubject(), message.getContent().toString());
        } catch (MessagingException | IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
