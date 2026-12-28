package com.qirsh.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.dto.JarResponse;
import com.qirsh.model.Jar;

public interface JarRepository extends JpaRepository<Jar, Long> {

    // These read plain values, so no wallet is loaded before it is locked.

    @Query("""
            select new com.qirsh.dto.JarResponse(j.walletId, j.name, w.balance, j.goal, j.createdAt)
            from Jar j join Wallet w on w.id = j.walletId
            where j.ownerWalletId = :ownerId and j.closedAt is null order by j.walletId
            """)
    List<JarResponse> findOpen(long ownerId);

    @Query("select j.walletId from Jar j where j.ownerWalletId = :ownerId and j.closedAt is null")
    List<Long> findOpenIds(long ownerId);

    @Query("select count(j) from Jar j where j.ownerWalletId = :ownerId and j.closedAt is null")
    long countOpen(long ownerId);

    @Query("""
            select count(j) > 0 from Jar j
            where j.ownerWalletId = :ownerId and j.closedAt is null and lower(j.name) = lower(:name)
            """)
    boolean existsOpen(long ownerId, String name);

    @Query("select count(j) > 0 from Jar j where j.walletId = :jarId and j.ownerWalletId = :ownerId")
    boolean isOwnedBy(long jarId, long ownerId);

    @Query("select count(j) > 0 from Jar j where j.walletId = :jarId and j.closedAt is null")
    boolean isOpen(long jarId);
}
