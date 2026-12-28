package com.qirsh.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.dto.SecurityResponse.OpenLogin;
import com.qirsh.model.Login;

public interface LoginRepository extends JpaRepository<Login, UUID> {

    @Query("""
            select new com.qirsh.dto.SecurityResponse$OpenLogin(l.id, l.device, l.createdAt,
                case when l.id = :current then true else false end)
            from Login l where l.userId = :userId and l.endedAt is null and l.expiresAt > :now order by l.createdAt desc
            """)
    List<OpenLogin> findOpen(long userId, UUID current, Instant now);

    /** Does nothing for someone else's. */
    @Modifying
    @Query("update Login l set l.endedAt = :now where l.id = :id and l.userId = :userId and l.endedAt is null")
    void end(UUID id, long userId, Instant now);

    @Modifying
    @Query("update Login l set l.endedAt = :now where l.userId = :userId and l.id <> :kept and l.endedAt is null")
    void endOthers(long userId, UUID kept, Instant now);

    @Modifying
    @Query("update Login l set l.endedAt = :now where l.userId = :userId and l.endedAt is null")
    void endAll(long userId, Instant now);

    @Modifying
    @Query("delete from Login l where l.expiresAt < :before")
    int deleteExpired(Instant before);
}
