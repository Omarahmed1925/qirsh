package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.springframework.http.MediaType;

import com.jayway.jsonpath.JsonPath;

/** Emails and files in the language that the person uses the app in. */
@IntegrationTest
class LanguageTest extends ApiTestSupport {

    private final String alice = newEmail(), bob = newEmail();

    @Test
    void aNewPersonGetsTheLinkInTheLanguageOfThePage() throws Exception {
        ask(alice, "ar-EG,ar;q=0.9,en;q=0.8");
        assertThat(mail.sentTo(alice).getLast().subject()).isEqualTo("افتح محفظتك في قرش");
        assertThat(mail.sentTo(alice).getLast().token()).isNotNull();
        ask(bob, "fr,ar;q=0.5");
        assertThat(mail.sentTo(bob).getLast().subject()).isEqualTo("Open your Qirsh wallet");
    }

    /** A stranger can ask for this email too. */
    @Test
    void anOwnerGetsEmailsInTheirOwnLanguageWhoeverAsks() throws Exception {
        register(alice);
        db.update("delete from sent_emails where email = ?", alice);
        ask(alice, "ar");
        assertThat(mail.sentTo(alice).getLast().subject()).isEqualTo("Get back into your Qirsh wallet");
    }

    @Test
    void emailsFollowTheLastLoginOrTheChoiceInTheApp() throws Exception {
        register(alice);
        String bobs = register(bob);
        mvc.perform(post("/auth/login").header("Accept-Language", "ar").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(alice, PASSWORD))).andExpect(status().isOk());
        askForMoney(bobs, 15_050);
        List<String> email = lastNotice(alice);
        assertThat(email.get(0)).isEqualTo("هناك من يطلب منك مالًا");
        assertThat(email.get(1)).contains("يطلب منك " + bob + " مبلغ 150.50 ج.م");

        String alices = accessToken(login(alice, PASSWORD));
        askForMoney(bobs, 100);
        assertThat(lastNotice(alice).getFirst()).isEqualTo("Someone asks you for money");
        choose(alices, "\"AR\"").andExpect(status().isNoContent());
        askForMoney(bobs, 200);
        assertThat(lastNotice(alice).getFirst()).isEqualTo("هناك من يطلب منك مالًا");
        choose(alices, "null").andExpect(status().isBadRequest());
        choose(alices, "\"FR\"").andExpect(status().isBadRequest());
        mvc.perform(put("/settings/language")).andExpect(status().isUnauthorized());
    }

    @Test
    void statementsAreInTheLanguageOfThePage() throws Exception {
        String login = register(alice);
        register(bob);
        topUp(login, 200_000).andExpect(status().isCreated());
        send(login, bob, "125075").andExpect(status().isCreated());
        String month = JsonPath.read(mvc.perform(as(login, get("/statements"))).andReturn().getResponse().getContentAsString(),
                "$.months[0]");
        String csv = new String(file(login, month, "csv"), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\ufeffالتاريخ,الوقت,الوصف,").contains(",إضافة مال,2000.00,,2000.00", ",إلى " + bob + ",,1250.75,749.25");
        byte[] pdf = file(login, month, "pdf");
        Files.write(Path.of("target", "arabic-statement.pdf"), pdf);
        try (var reader = new PdfReader(pdf)) {
            assertThat(reader.getNumberOfPages()).isEqualTo(1);
            assertThat(reader.getInfo().get("Title")).startsWith("كشف حساب قرش، ");
        }
    }

    private byte[] file(String login, String month, String format) throws Exception {
        return mvc.perform(as(login, get("/statements/" + month).param("format", format)).header("Accept-Language", "ar"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    }

    private void ask(String email, String languages) throws Exception {
        mvc.perform(post("/auth/register").remoteAddress(newIp()).header("Accept-Language", languages)
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\"}")).andExpect(status().isAccepted());
    }

    private void askForMoney(String login, long amount) throws Exception {
        mvc.perform(as(login, post("/requests")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromEmail\":\"%s\",\"amount\":%d}".formatted(alice, amount))).andExpect(status().isCreated());
    }

    private org.springframework.test.web.servlet.ResultActions choose(String login, String language) throws Exception {
        return mvc.perform(as(login, put("/settings/language")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"language\":" + language + "}"));
    }

    private List<String> lastNotice(String email) {
        return db.query("select subject, text from notices where email = ? order by id desc limit 1",
                (row, n) -> List.of(row.getString(1), row.getString(2)), email).getFirst();
    }
}
