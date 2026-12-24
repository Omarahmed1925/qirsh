package com.qirsh.transfer;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    Optional<Transfer> findByIdempotencyKey(UUID idempotencyKey);

    /** Newest first. Wallets and users are fetched here so the list costs one query, not one per row. */
    @Query(value = """
            select t from Transfer t
            join fetch t.from f left join fetch f.user
            join fetch t.to r left join fetch r.user
            where f.id = :walletId or r.id = :walletId
            order by t.id desc
            """,
            countQuery = "select count(t) from Transfer t where t.from.id = :walletId or t.to.id = :walletId")
    Page<Transfer> findForWallet(long walletId, Pageable pageable);
}
