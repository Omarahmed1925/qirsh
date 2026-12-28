package com.qirsh.service;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.AdminWalletResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.NotificationKind;
import com.qirsh.model.Role;
import com.qirsh.model.User;
import com.qirsh.model.Wallet;
import com.qirsh.model.WalletStatus;
import com.qirsh.model.WalletStatusChange;
import com.qirsh.model.WalletType;
import com.qirsh.repository.UserRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.repository.WalletStatusChangeRepository;
import com.qirsh.util.Words;

/** Stops a wallet's money and lets it move again. {@link TransferService} refuses payments from and to a frozen wallet. */
@Service
public class WalletFreezeService {

    /** The longest history an answer has. A reason has at most 500 characters, so an answer stays small. */
    private static final int MAX_HISTORY = 100;

    /** How many admins must be left who can work when one is frozen. */
    private static final int ADMINS_THAT_STAY = 2;

    private final WalletRepository wallets;
    private final WalletStatusChangeRepository changes;
    private final UserRepository users;
    private final Notices notices;
    private final NotificationService notifications;

    WalletFreezeService(WalletRepository wallets, WalletStatusChangeRepository changes, UserRepository users,
            Notices notices, NotificationService notifications) {
        this.wallets = wallets;
        this.changes = changes;
        this.users = users;
        this.notices = notices;
        this.notifications = notifications;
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

    /** One transaction: the wallet changes, the history says why and the owner gets an email, or none of these. */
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
        if (status == WalletStatus.FROZEN && wallet.getUser().getRole() == Role.ADMIN) {
            requireOtherAdmins(wallet.getUser(), adminId);
        }
        wallet.changeStatus(status);
        changes.save(new WalletStatusChange(wallet, reason, users.getReferenceById(adminId)));
        tellOwner(wallet);
        notifications.add(walletId, status == WalletStatus.FROZEN ? NotificationKind.FROZEN : NotificationKind.UNFROZEN, null, null);
        return withHistory(wallet);
    }

    /**
     * A frozen admin has no powers, so without this, one dishonest admin could freeze all others and be the only one
     * left. Two always stay, so there is one who can undo what the other did. All of them hear of it.
     */
    private void requireOtherAdmins(User admin, long byAdminId) {
        users.lockAdmins();
        List<String> others = users.findWorkingAdmins().stream().filter(email -> !email.equals(admin.getEmail())).toList();
        if (others.size() < ADMINS_THAT_STAY) {
            throw ApiException.unprocessable("TOO_FEW_ADMINS", "This is an admin's wallet, and a frozen admin can't work. "
                    + "At least " + ADMINS_THAT_STAY + " others must be left, so it stays as it is.");
        }
        String by = users.findById(byAdminId).orElseThrow().getEmail();
        for (String email : others) {
            notices.add(email, Words.of("An admin's wallet was frozen", "تم تجميد محفظة مشرف"), Words.of("""
                    %s froze the wallet of %s, who can't use the admin page until it is unfrozen.

                    If this is wrong, open the admin page and unfreeze it.
                    """, """
                    جمّد %s محفظة %s، ولا يمكن لصاحبها استخدام صفحة الإدارة حتى يُلغى التجميد.

                    إذا كان هذا خطأ، فافتح صفحة الإدارة وألغِ التجميد.
                    """).with(by, admin.getEmail()));
        }
    }

    /** Not why: a reason is only for admins. */
    private void tellOwner(Wallet wallet) {
        if (wallet.isActive()) {
            notices.add(wallet.getUser().getEmail(), Words.of("Your Qirsh wallet works again", "محفظتك في قرش تعمل من جديد"), Words.of("""
                    Your wallet isn't frozen any more. You can send, add and receive money again.
                    """, """
                    لم تعد محفظتك مجمدة. يمكنك الإرسال والإضافة والاستلام من جديد.
                    """));
        } else {
            notices.add(wallet.getUser().getEmail(), Words.of("Your Qirsh wallet is frozen", "تم تجميد محفظتك في قرش"), Words.of("""
                    We froze your wallet, so you can't send, add or receive money for now. Your money is still there.

                    We'll email you when it works again.
                    """, """
                    جمّدنا محفظتك، فلا يمكنك الإرسال أو الإضافة أو الاستلام الآن. مالك ما زال فيها.

                    سنرسل إليك رسالة عندما تعمل من جديد.
                    """));
        }
    }

    private AdminWalletResponse withHistory(Wallet wallet) {
        // One more than we show, to know whether there are older ones.
        var newest = changes.findForWallet(wallet.getId(), Limit.of(MAX_HISTORY + 1));
        return new AdminWalletResponse(wallet.getId(), wallet.getUser().getEmail(), wallet.getStatus(),
                newest.stream().limit(MAX_HISTORY).toList(), newest.size() > MAX_HISTORY);
    }
}
