package com.qirsh.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.model.Language;
import com.qirsh.model.Role;
import com.qirsh.model.User;
import com.qirsh.model.UserStatus;

import jakarta.persistence.LockModeType;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.email = :email")
    Optional<User> findByEmailForUpdate(String email);

    @Modifying
    @Query("update User u set u.language = :language where u.id = :id")
    void setLanguage(long id, Language language);

    /**
     * What this person may do now. An admin whose wallet is frozen is only a user: if someone else got into the account,
     * they must not be able to use it to unfreeze a wallet or release a payment.
     */
    default Role powersOf(long id, Role role) {
        return role == Role.ADMIN && isFrozen(id) ? Role.USER : role;
    }

    @Query("select count(w) > 0 from Wallet w where w.user.id = :id and w.status = com.qirsh.model.WalletStatus.FROZEN")
    boolean isFrozen(long id);

    /** The emails of the admins who can do something now. See {@link #powersOf}. */
    @Query("""
            select u.email from User u
            where u.role = com.qirsh.model.Role.ADMIN and u.status = com.qirsh.model.UserStatus.ACTIVE
                and u.emailVerifiedAt is not null
                and not exists (select w.id from Wallet w where w.user = u and w.status = com.qirsh.model.WalletStatus.FROZEN)
            """)
    List<String> findWorkingAdmins();

    /** Whoever else changes which admins can work waits until our transaction ends. Two numbers, so it never clashes with the locks on emails. */
    @Query(value = "select cast(pg_advisory_xact_lock(13092, 1) as text)", nativeQuery = true)
    String lockAdmins();

    /** Empty unless the account has this status, was verified at exactly this moment, and this login of it wasn't ended. */
    @Query("""
            select u.role from User u where u.id = :id and u.status = :status and u.emailVerifiedAt = :verifiedAt
                and exists (select l.id from Login l where l.id = :login and l.userId = u.id and l.endedAt is null)
            """)
    Optional<Role> findRole(long id, UserStatus status, Instant verifiedAt, UUID login);
}
