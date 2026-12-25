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

    /** {@code verifiedAt} must not be null: Spring Data would then look for accounts that aren't verified. */
    boolean existsByIdAndStatusAndEmailVerifiedAt(long id, UserStatus status, Instant verifiedAt);
}
