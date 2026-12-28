package com.qirsh.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.model.Wallet;

import jakarta.persistence.LockModeType;

public interface WalletRepository extends JpaRepository<Wallet, Long> {

    /** SELECT ... FOR UPDATE: anyone else who wants this row waits until our transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.id = :id")
    Optional<Wallet> findByIdForUpdate(long id);

    Optional<Wallet> findByUserId(long userId);

    // These return only the id on purpose. Loading a Wallet before it is locked would leave its old
    // balance in the persistence context, and the later locking query would hand that same object back.

    @Query("select w.user.email from Wallet w where w.id = :walletId")
    String findEmailById(long walletId);

    @Query("select w.id from Wallet w where w.user.id = :userId")
    Optional<Long> findIdByUserId(long userId);

    /** Only for a verified address. Otherwise money could go to someone who merely typed that address in. */
    @Query("select w.id from Wallet w where w.user.email = :email and w.user.emailVerifiedAt is not null")
    Optional<Long> findIdByUserEmail(String email);

    @Query("select count(w) > 0 from Wallet w where w.id in (:id, :otherId) and w.type = com.qirsh.model.WalletType.JAR")
    boolean isOneAJar(long id, long otherId);

    @Query("select w.id from Wallet w where w.type = com.qirsh.model.WalletType.SYSTEM and w.currency = 'EGP'")
    Optional<Long> findSystemWalletId();

    /** Someone who is suspended can't log in, and nothing may move their money for them either. */
    @Query("select count(w) > 0 from Wallet w where w.id = :walletId and w.user.status = com.qirsh.model.UserStatus.ACTIVE")
    boolean isOwnerActive(long walletId);
}
