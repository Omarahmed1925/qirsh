package com.qirsh.wallet;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface WalletRepository extends JpaRepository<Wallet, Long> {

    /** SELECT ... FOR UPDATE: anyone else who wants this row waits until our transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.id = :id")
    Optional<Wallet> findByIdForUpdate(long id);

    Optional<Wallet> findByUserId(long userId);

    // These return only the id on purpose. Loading a Wallet before it is locked would leave its old
    // balance in the persistence context, and the later locking query would hand that same object back.

    @Query("select w.id from Wallet w where w.user.id = :userId")
    Optional<Long> findIdByUserId(long userId);

    @Query("select w.id from Wallet w where w.user.email = :email")
    Optional<Long> findIdByUserEmail(String email);

    @Query("select w.id from Wallet w where w.type = com.qirsh.wallet.WalletType.SYSTEM and w.currency = 'EGP'")
    Optional<Long> findSystemWalletId();
}
