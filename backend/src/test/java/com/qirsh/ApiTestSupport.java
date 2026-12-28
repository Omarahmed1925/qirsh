package com.qirsh;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;

/** What a person does through the API: ask for a link, use it, log in, move money. */
abstract class ApiTestSupport {

    static final String PASSWORD = "correct horse";

    private static final AtomicInteger IPS = new AtomicInteger();

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired TestMailSender mail;

    static String newEmail() {
        return UUID.randomUUID() + "@test.example";
    }

    /** One IP address can only ask for a few emails, and MockMvc would send every request from the same one. */
    static String newIp() {
        int n = IPS.incrementAndGet();
        return "10.%d.%d.%d".formatted(n >> 16, n >> 8 & 255, n & 255);
    }

    /** Asks for a link, reads the email, chooses a password. Returns the login token. */
    String register(String email) throws Exception {
        return accessToken(verify(linkFor(email), PASSWORD).andExpect(status().isOk()));
    }

    /** Opens an account, makes it an admin the only way there is, and logs in. Returns the login token. */
    String registerAdmin(String email) throws Exception {
        register(email);
        db.update("update users set role = 'ADMIN' where email = ?", email);
        return accessToken(login(email, PASSWORD).andExpect(status().isOk()));
    }

    ResultActions reverse(String token, long transferId) throws Exception {
        return reverse(token, transferId, "Sent twice by mistake");
    }

    ResultActions reverse(String token, long transferId, String reason) throws Exception {
        return mvc.perform(as(token, post("/admin/transfers/" + transferId + "/reverse"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + reason + "\"}"));
    }

    /** Asks for a link and returns its token from the email. */
    String linkFor(String email) throws Exception {
        askForLink(email).andExpect(status().isAccepted());
        return mail.sentTo(email).getLast().token();
    }

    ResultActions askForLink(String email) throws Exception {
        return askForLink(email, newIp());
    }

    ResultActions askForLink(String email, String ip) throws Exception {
        return auth("register", "{\"email\":\"%s\"}".formatted(email), ip);
    }

    ResultActions check(String link) throws Exception {
        return auth("link", "{\"token\":\"%s\"}".formatted(link));
    }

    ResultActions verify(String link, String password) throws Exception {
        return auth("verify", "{\"token\":\"%s\",\"password\":\"%s\"}".formatted(link, password));
    }

    ResultActions login(String email, String password) throws Exception {
        return login(email, password, "127.0.0.1");
    }

    ResultActions login(String email, String password, String ip) throws Exception {
        return auth("login", "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password), ip);
    }

    private ResultActions auth(String action, String json) throws Exception {
        return auth(action, json, "127.0.0.1");
    }

    ResultActions auth(String action, String json, String ip) throws Exception {
        return mvc.perform(post("/auth/" + action).remoteAddress(ip).contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    static String accessToken(ResultActions answer) throws Exception {
        return JsonPath.read(answer.andReturn().getResponse().getContentAsString(), "$.accessToken");
    }

    ResultActions topUp(String token, long amount) throws Exception {
        return mvc.perform(as(token, post("/wallets/me/top-up")).header("Idempotency-Key", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + amount + "}"));
    }

    ResultActions send(String token, String toEmail, String amount) throws Exception {
        return send(token, toEmail, amount, UUID.randomUUID());
    }

    ResultActions send(String token, String toEmail, String amount, UUID key) throws Exception {
        return mvc.perform(as(token, post("/transfers")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"toEmail\":\"%s\",\"amount\":%s}".formatted(toEmail, amount)));
    }

    static MockHttpServletRequestBuilder as(String token, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + token);
    }
}
