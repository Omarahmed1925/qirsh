package com.qirsh.repository;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.dto.WalletChangeResponse;
import com.qirsh.model.WalletStatusChange;

public interface WalletStatusChangeRepository extends JpaRepository<WalletStatusChange, Long> {

    /** Newest first. */
    @Query("""
            select new com.qirsh.dto.WalletChangeResponse(c.id, c.status, c.reason, c.admin.email, c.createdAt)
            from WalletStatusChange c
            where c.wallet.id = :walletId
            order by c.id desc
            """)
    List<WalletChangeResponse> findForWallet(long walletId, Limit limit);
}
