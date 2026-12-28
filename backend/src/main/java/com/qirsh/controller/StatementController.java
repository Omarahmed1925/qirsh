package com.qirsh.controller;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.YearMonth;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.Statement;
import com.qirsh.model.Language;
import com.qirsh.exception.ApiException;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.StatementCsv;
import com.qirsh.service.StatementLimit;
import com.qirsh.service.StatementPdf;
import com.qirsh.service.StatementService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;

/** The wallet always comes from the login token, never from the request. */
@RestController
@Tag(name = "Statements")
public class StatementController {

    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

    /** A file is sent in pieces of this many bytes, and the time is checked before each. */
    private static final int PIECE = 8 * 1024;

    /** Lower case, because these are the values in the address and the file's extension. */
    enum Format { pdf, csv }

    record Months(List<String> months) {
    }

    private final StatementService service;
    private final StatementLimit limit;
    private final WalletRepository wallets;
    private final Duration sendWithin;

    StatementController(StatementService service, StatementLimit limit, WalletRepository wallets,
            @Value("${app.statements.send-within}") Duration sendWithin) {
        this.service = service;
        this.limit = limit;
        this.wallets = wallets;
        this.sendWithin = sendWithin;
    }

    @GetMapping("/statements")
    @Operation(summary = "The months you can download, newest first",
            description = "Every month from your first transfer to now, such as 2026-12. Months are in Cairo time.")
    Months months(@AuthenticationPrincipal Jwt login) {
        return new Months(service.months(walletOf(login)).stream().map(YearMonth::toString).toList());
    }

    @GetMapping("/statements/{month}")
    @Operation(summary = "Download a month of your transfers as a PDF or CSV file")
    void download(@AuthenticationPrincipal Jwt login, @PathVariable YearMonth month, @RequestParam Format format,
            @RequestHeader(name = HttpHeaders.ACCEPT_LANGUAGE, required = false) String acceptLanguage, HttpServletResponse response) throws IOException {
        long walletId = walletOf(login);
        // Sent from inside the turn: someone who reads slowly keeps the file in memory, and can only do that once.
        try (var turn = limit.turnOf(walletId)) {
            byte[] file = limit.make(() -> {
                Statement statement = service.statement(walletId, login.getClaimAsString("email"), month,
                        Language.of(acceptLanguage));
                return format == Format.pdf ? StatementPdf.write(statement) : StatementCsv.write(statement);
            });
            String name = "qirsh-statement-" + month + "." + format;
            response.setContentType((format == Format.pdf ? MediaType.APPLICATION_PDF : CSV).toString());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(name).build().toString());
            response.setContentLength(file.length);
            // Ending the connection is how the browser finds out that a file isn't complete.
            response.setHeader(HttpHeaders.CONNECTION, "close");
            send(file, response.getOutputStream());
        }
    }

    /**
     * Stops when the time is over, however little is left. The connection then ends before the length that was promised,
     * so the browser shows a failed download and never a short file that looks complete.
     */
    private void send(byte[] file, OutputStream out) {
        long started = System.nanoTime();
        try {
            for (int from = 0; from < file.length && System.nanoTime() - started < sendWithin.toNanos(); from += PIECE) {
                out.write(file, from, Math.min(PIECE, file.length - from));
            }
        } catch (IOException e) {
            // The page was closed, or nothing was read for so long that the web server gave up. Nobody is left to tell.
        }
    }

    private long walletOf(Jwt login) {
        return wallets.findIdByUserId(Long.parseLong(login.getSubject())).orElseThrow(
                () -> ApiException.notFound("WALLET_NOT_FOUND", "This account has no wallet."));
    }
}
