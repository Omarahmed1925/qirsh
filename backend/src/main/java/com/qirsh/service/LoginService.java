package com.qirsh.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.SecurityResponse.OpenLogin;
import com.qirsh.model.Login;
import com.qirsh.repository.LoginRepository;

/** Where someone is logged in, and ending those logins. */
@Service
public class LoginService {

    private final LoginRepository logins;

    LoginService(LoginRepository logins) {
        this.logins = logins;
    }

    @Transactional
    public UUID open(long userId, String device, Instant now, Instant expiresAt) {
        return logins.save(new Login(userId, device, now, expiresAt)).getId();
    }

    /** Newest first. {@code current} is the login that asks. */
    @Transactional(readOnly = true)
    public List<OpenLogin> list(long userId, UUID current) {
        return logins.findOpen(userId, current, Instant.now());
    }

    /** Ending one twice is fine, and so is one that isn't there: either way it doesn't work any more. */
    @Transactional
    public void end(UUID id, long userId) {
        logins.end(id, userId, Instant.now());
    }

    @Transactional
    public void endOthers(long userId, UUID kept) {
        logins.endOthers(userId, kept, Instant.now());
    }

    @Transactional
    public void endAll(long userId) {
        logins.endAll(userId, Instant.now());
    }

    /** Their tokens stopped working long ago. */
    @Scheduled(cron = "0 23 * * * *")
    @Transactional
    public void forgetOld() {
        logins.deleteExpired(Instant.now().minus(Duration.ofDays(1)));
    }
}
