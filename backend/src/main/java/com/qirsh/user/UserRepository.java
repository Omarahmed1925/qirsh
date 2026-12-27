package com.qirsh.user;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.email = :email")
    Optional<User> findByEmailForUpdate(String email);

    boolean existsByEmailAndEmailVerifiedAtIsNotNull(String email);

    /** Empty unless the account has this status and was verified at exactly this moment. */
    @Query("select u.role from User u where u.id = :id and u.status = :status and u.emailVerifiedAt = :verifiedAt")
    Optional<Role> findRole(long id, UserStatus status, Instant verifiedAt);
}
