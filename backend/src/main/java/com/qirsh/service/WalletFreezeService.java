package com.qirsh.service;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.AdminWalletResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Wallet;
import com.qirsh.model.WalletStatus;
import com.qirsh.model.WalletStatusChange;
import com.qirsh.model.WalletType;
import com.qirsh.repository.UserRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.repository.WalletStatusChangeRepository;

/** Stops a wallet's money and lets it move again. {@link TransferService} refuses payments from and to a frozen wallet. */
@Service
public class WalletFreezeService {

    /** The longest history an answer has. A reason has at most 500 characters, so an answer stays small. */
    private static final int MAX_HISTORY = 100;

    private final WalletRepository wallets;
    private final WalletStatusChangeRepository changes;
    private final UserRepository users;

    WalletFreezeService(WalletRepository wallets, WalletStatusChangeRepository changes, UserRepository users) {
        this.wallets = wallets;
        this.changes = changes;
        this.users = users;
    }

    /** Repeatable read, so the status and the history are from the same moment. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminWalletResponse find(String email) {
        Wallet wallet = wallets.findIdByUserEmail(AuthService.normalize(email)).flatMap(wallets::findById).orElseThrow(
                () -> ApiException.notFound("WALLET_NOT_FOUND", "Nobody has an account with this email."));
        return withHistory(wallet);
    }

    @Transactional
    public AdminWalletResponse freeze(long walletId, String reason, long adminId) {
        return change(walletId, WalletStatus.FROZEN, reason, adminId);
    }

    @Transactional
    public AdminWalletResponse unfreeze(long walletId, String reason, long adminId) {
        return change(walletId, WalletStatus.ACTIVE, reason, adminId);
    }

    /** One transaction: the wallet changes and the history says why, or neither. */
    private AdminWalletResponse change(long walletId, WalletStatus status, String reason, long adminId) {
        // Locked before it's read, like in a transfer. So this waits for payments that are under way, and every later one
        // waits for this and then sees the new status. Of two admins at once, the second finds what the first did.
        Wallet wallet = wallets.findByIdForUpdate(walletId).filter(w -> w.getType() == WalletType.USER).orElseThrow(
                () -> ApiException.notFound("WALLET_NOT_FOUND", "This wallet doesn't exist."));
        if (wallet.getUser().getId() == adminId) {
            throw ApiException.unprocessable("OWN_WALLET",
                    "You can't freeze or unfreeze your own wallet. Ask another admin.");
        }
        if (wallet.getStatus() == status) {
            throw status == WalletStatus.FROZEN
                    ? ApiException.conflict("ALREADY_FROZEN", "This wallet is already frozen.")
                    : ApiException.conflict("NOT_FROZEN", "This wallet isn't frozen.");
        }
        wallet.changeStatus(status);
        changes.save(new WalletStatusChange(wallet, reason, users.getReferenceById(adminId)));
        return withHistory(wallet);
    }

    private AdminWalletResponse withHistory(Wallet wallet) {
        // One more than we show, to know whether there are older ones.
        var newest = changes.findForWallet(wallet.getId(), Limit.of(MAX_HISTORY + 1));
        return new AdminWalletResponse(wallet.getId(), wallet.getUser().getEmail(), wallet.getStatus(),
                newest.stream().limit(MAX_HISTORY).toList(), newest.size() > MAX_HISTORY);
    }
}
