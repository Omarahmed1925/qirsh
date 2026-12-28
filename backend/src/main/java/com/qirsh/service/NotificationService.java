package com.qirsh.service;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.NotificationResponse;
import com.qirsh.model.Notification;
import com.qirsh.model.NotificationKind;
import com.qirsh.repository.NotificationRepository;

/** What the app tells people about their wallet. Emails about the same things go through {@link Notices}. */
@Service
public class NotificationService {

    private static final int MOST_LISTED = 50;

    private final NotificationRepository notifications;

    NotificationService(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    /** Joins the transaction of what it is about, and refuses to run without one. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(long walletId, NotificationKind kind, Long otherWalletId, Long amount) {
        notifications.save(new Notification(walletId, kind, otherWalletId, amount));
    }

    /** The newest ones, and how many of all are unread. Both are from the same moment. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Newest newest(long walletId) {
        return new Newest(notifications.findNewest(walletId, Limit.of(MOST_LISTED)),
                notifications.countByWalletIdAndReadAtIsNull(walletId));
    }

    public record Newest(List<NotificationResponse> items, long unread) {
    }

    /** Only up to the last one the person has seen, so one that arrives just now stays unread. */
    @Transactional
    public void markRead(long walletId, long upTo) {
        notifications.markRead(walletId, upTo, Instant.now());
    }
}
