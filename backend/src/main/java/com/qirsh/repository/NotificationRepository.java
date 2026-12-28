package com.qirsh.repository;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.dto.NotificationResponse;
import com.qirsh.model.Notification;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    @Query("""
            select new com.qirsh.dto.NotificationResponse(n.id, n.kind, u.email, n.amount, n.createdAt, n.readAt is not null)
            from Notification n left join Wallet w on w.id = n.otherWalletId left join w.user u
            where n.walletId = :walletId order by n.id desc
            """)
    List<NotificationResponse> findNewest(long walletId, Limit limit);

    long countByWalletIdAndReadAtIsNull(long walletId);

    @Modifying
    @Query("update Notification n set n.readAt = :now where n.walletId = :walletId and n.id <= :upTo and n.readAt is null")
    void markRead(long walletId, long upTo, Instant now);
}
