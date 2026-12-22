package com.weddingflow.notification.internal.app;

import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.internal.persistence.EmailQueueRepository;
import com.weddingflow.notification.internal.transport.EmailTransport;
import com.weddingflow.notification.internal.transport.OutgoingEmail;
import com.weddingflow.notification.internal.transport.SmtpTransport;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;
import com.weddingflow.wedding.WeddingQueries;

/**
 * Slice 7.9: the guest emails as guests get them, rendered by the real content providers
 * ({@code INVITATION}, {@code RSVP_CONFIRMATION}) and sent through the worker: the couple's
 * {@code Reply-To} (A-09, D-85) when the wedding has a contact email and none when it hasn't, the
 * D-18 confirmation (one summary per household over quick edits, current answers, no link, no
 * token, no dietary notes) in the wedding's language, no secrets or addresses in the logs (TM-I),
 * and one round trip through SMTP to Mailpit. The couple's address is read under the message's own
 * wedding only (RLS, TENANCY T2).
 */
@ExtendWith(OutputCaptureExtension.class)
class GuestEmailsIT extends AbstractPostgresIT {

    private static final String FROM = "WeddingFlow <no-reply@weddingflow.invalid>";
    private static final Pattern LINK = Pattern.compile("https://app\\.weddingflow\\.invalid/rsvp#([A-Za-z0-9_-]+)");

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    EmailQueueRepository repository;

    @Autowired
    List<EmailContentProvider> providers;

    @Autowired
    TenantContext tenantContext;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    Clock clock;

    @Autowired
    WeddingQueries weddingQueries;

    private final List<Object> events = new CopyOnWriteArrayList<>();
    private final RecordingTransport transport = new RecordingTransport();
    private WeddingApi api;
    private User owner;
    private String ip;

    @BeforeEach
    void setUp() throws Exception {
        try (Connection su = PostgresTestContainer.connectAsSuperuser(); Statement st = su.createStatement()) {
            st.execute("DELETE FROM notification.email_message");
        }
        events.clear();
        transport.reset();
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        ip = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "."
                + ThreadLocalRandom.current().nextInt(1, 255);
    }

    @Test
    void theInvitationAndTheConfirmationReplyToTheCoupleAndTheConfirmationSummarizesTheFinalAnswers(
            CapturedOutput output) throws Exception {
        UUID wedding = api.createWedding(owner, Map.of("contactEmail", "dana.noa@example.test")).id();
        String path = "/api/v1/weddings/" + wedding;
        UUID fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        UUID household = household(path, "The Levis", "levis@example.test", "Ruth", "Ori");

        send(path, household);
        assertThat(dispatcher(transport).dispatchDue()).isEqualTo(1);
        OutgoingEmail invitation = transport.sent().getFirst();
        assertThat(invitation.to()).isEqualTo("levis@example.test");
        assertThat(invitation.replyTo()).contains("dana.noa@example.test");
        assertThat(invitation.subject()).startsWith("You're invited to the wedding of ");
        String token = token(invitation.text());

        // Two quick saves: one coalesced confirmation, rendered from the final answers (D-18).
        JsonNode page = rsvp(token, null).body();
        String ruth = guestId(page, "Ruth");
        String ori = guestId(page, "Ori");
        assertThat(rsvp(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(ruth, true, null, null),
                answer(ori, true, null, null))))
                .body().get("confirmationEmailSent").asBoolean()).isTrue();
        assertThat(rsvp(token, Map.of("rsvpVersion", 1, "answers", List.of(answer(ruth, true, fish, "No nuts please"),
                answer(ori, false, null, null)))).status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE kind = 'RSVP_CONFIRMATION'"))
                .isEqualTo(1);
        assertThat(dispatcher(transport).dispatchDue()).as("not due for 5 minutes").isZero();
        makeDue();

        transport.reset();
        assertThat(dispatcher(transport).dispatchDue()).isEqualTo(1);
        OutgoingEmail confirmation = transport.sent().getFirst();
        assertThat(confirmation.to()).isEqualTo("levis@example.test");
        assertThat(confirmation.from()).isEqualTo(FROM);
        assertThat(confirmation.replyTo()).contains("dana.noa@example.test");
        assertThat(confirmation.subject()).isEqualTo("Your RSVP for the wedding of Dana & Noa");
        assertThat(confirmation.text())
                .contains("Dear The Levis,", "- Ruth: attending, meal: Fish", "- Ori: not attending")
                .doesNotContain("No nuts").doesNotContain("rsvp#").doesNotContain(token).doesNotContain("http");
        assertThat(confirmation.html())
                .contains("<li><bdi>Ruth</bdi>: attending, meal: <bdi>Fish</bdi></li>")
                .doesNotContain("No nuts").doesNotContain("<a ").doesNotContain(token);
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE kind = 'RSVP_CONFIRMATION' "
                + "AND status = 'SENT'")).isEqualTo(1);

        // Sent once: another pass sends nothing more.
        assertThat(dispatcher(transport).dispatchDue()).isZero();
        assertThat(transport.sent()).hasSize(1);

        // No token or address in any log line (THREAT_MODEL TM-I, D-14).
        assertThat(output.getAll()).doesNotContain(token).doesNotContain("levis@example.test")
                .doesNotContain("dana.noa@example.test");
    }

    @Test
    void withoutAContactEmailGuestEmailsHaveNoReplyToAndAChangedOneAppliesToTheNextEmail() throws Exception {
        Response created = api.createWedding(owner);
        UUID wedding = created.id();
        String path = "/api/v1/weddings/" + wedding;
        UUID household = household(path, "The Cohens", "cohens@example.test", "Avi");

        send(path, household);
        dispatcher(transport).dispatchDue();
        OutgoingEmail invitation = transport.sent().getFirst();
        assertThat(invitation.replyTo()).isEmpty();
        String token = token(invitation.text());
        String avi = guestId(rsvp(token, null).body(), "Avi");
        assertThat(rsvp(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(avi, false, null, null))))
                .status()).isEqualTo(200);

        // Set after the RSVP but before the send: the address is read at render time.
        assertThat(api.patchJson(owner, path, Map.of("contactEmail", "couple@example.test", "version",
                created.version())).status()).isEqualTo(200);
        makeDue();
        transport.reset();
        dispatcher(transport).dispatchDue();
        assertThat(transport.sent()).singleElement().satisfies(email -> {
            assertThat(email.subject()).startsWith("Your RSVP");
            assertThat(email.replyTo()).contains("couple@example.test");
            assertThat(email.text()).contains("- Avi: not attending");
        });
    }

    /** A Hebrew wedding, end to end through SMTP: Mailpit shows the Reply-To and the RTL summary. */
    @Test
    void aHebrewConfirmationArrivesInMailpitWithTheCouplesReplyTo() throws Exception {
        UUID wedding = api.createWedding(owner, Map.of("locale", "he", "partner1Name", "דנה", "partner2Name", "נועה",
                "contactEmail", "couple@example.test")).id();
        String path = "/api/v1/weddings/" + wedding;
        UUID household = household(path, "Levi family", "levis@example.test", "Ruth", "Ori");
        send(path, household);
        dispatcher(transport).dispatchDue();
        String token = token(transport.sent().getFirst().text());
        JsonNode page = rsvp(token, null).body();
        rsvp(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(guestId(page, "Ruth"), true, null, null),
                answer(guestId(page, "Ori"), false, null, null))));
        makeDue();

        HttpClient http = HttpClient.newHttpClient();
        http.send(HttpRequest.newBuilder(mailpit("/api/v1/messages")).DELETE().build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(dispatcher(smtp()).dispatchDue()).isEqualTo(1);

        DocumentContext list = awaitMessage(http);
        DocumentContext message = get(http, "/api/v1/message/" + list.read("$.messages[0].ID", String.class));
        assertThat(message.read("$.To[*].Address", List.class)).containsExactly("levis@example.test");
        assertThat(message.read("$.ReplyTo[*].Address", List.class)).containsExactly("couple@example.test");
        assertThat(message.read("$.Subject", String.class)).isEqualTo("התשובות שלכם לחתונה של דנה ונועה");
        assertThat(message.read("$.HTML", String.class))
                .contains("<div dir=\"rtl\" lang=\"he\">", "<bdi>Levi family</bdi> היקרים,", "<bdi>Ruth</bdi>: מגיע/ה")
                .doesNotContain(token);
        assertThat(message.read("$.Text", String.class)).contains("- Ruth: מגיע/ה").doesNotContain("rsvp#");
    }

    /**
     * D-112: a solo guest ("Add guest": one person, the household named after them) gets emails
     * that speak to them and never say "household", in English and Hebrew; a plus-one they name
     * doesn't turn the invitation into a household one.
     */
    @Test
    void aSoloGuestsEmailsSpeakToThemWithoutHouseholdWording() throws Exception {
        UUID wedding = api.createWedding(owner).id();
        String path = "/api/v1/weddings/" + wedding;
        UUID dana = solo(path, "Dana", "Levi", "dana@example.test");

        send(path, dana);
        dispatcher(transport).dispatchDue();
        OutgoingEmail invitation = transport.sent().getFirst();
        assertThat(invitation.text()).contains("Dear Dana Levi,", "This link is personal to you. Please don't forward it.")
                .doesNotContainIgnoringCase("household");
        assertThat(invitation.html()).contains("<p>Dear Dana Levi,</p>").doesNotContainIgnoringCase("household");
        String token = token(invitation.text());
        String danaId = guestId(rsvp(token, null).body(), "Dana");
        Map<String, Object> ron = new LinkedHashMap<>();
        ron.put("firstName", "Ron");
        ron.put("ageGroup", "ADULT");
        ron.put("attending", true);
        Response saved = rsvp(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(danaId, true, null, null)),
                "plusOnes", List.of(ron)));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
        makeDue();
        transport.reset();
        dispatcher(transport).dispatchDue();
        assertThat(transport.sent()).singleElement().satisfies(email -> {
            assertThat(email.text()).contains("Dear Dana Levi,", "- Dana Levi: attending", "- Ron: attending")
                    .doesNotContainIgnoringCase("household");
        });

        UUID hebrewWedding = api.createWedding(owner, Map.of("locale", "he", "partner1Name", "דנה",
                "partner2Name", "נועה")).id();
        String hebrew = "/api/v1/weddings/" + hebrewWedding;
        UUID ruth = solo(hebrew, "Ruth", "Cohen", "ruth@example.test");
        transport.reset();
        send(hebrew, ruth);
        dispatcher(transport).dispatchDue();
        OutgoingEmail hebrewInvitation = transport.sent().getFirst();
        assertThat(hebrewInvitation.html()).contains("<p>שלום <bdi>Ruth Cohen</bdi>,</p>", "מזמינים אותך לחתונתם",
                "הקישור אישי עבורך").doesNotContain("משק הבית").doesNotContain("היקרים");
        assertThat(hebrewInvitation.text()).contains("שלום Ruth Cohen,").doesNotContain("משק הבית");
        String hebrewToken = token(hebrewInvitation.text());
        String ruthId = guestId(rsvp(hebrewToken, null).body(), "Ruth");
        rsvp(hebrewToken, Map.of("rsvpVersion", 0, "answers", List.of(answer(ruthId, false, null, null))));
        makeDue();
        transport.reset();
        dispatcher(transport).dispatchDue();
        assertThat(transport.sent()).singleElement().satisfies(email -> {
            assertThat(email.subject()).isEqualTo("התשובות שלך לחתונה של דנה ונועה");
            assertThat(email.text()).startsWith("שלום Ruth Cohen,").doesNotContain("היקרים");
        });
    }

    /** TENANCY T2: the couple's address is read under the bound wedding only; another wedding's is invisible. */
    @Test
    void theCouplesAddressIsReadOnlyUnderItsOwnWedding() throws Exception {
        UUID a = api.createWedding(owner, Map.of("contactEmail", "a@example.test")).id();
        UUID b = api.createWedding(owner, Map.of("contactEmail", "b@example.test")).id();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        Optional<String> own = tenantContext.callAs(WeddingId.of(a),
                () -> tx.execute(s -> weddingQueries.guestReplyTo(WeddingId.of(a))));
        Optional<String> other = tenantContext.callAs(WeddingId.of(a),
                () -> tx.execute(s -> weddingQueries.guestReplyTo(WeddingId.of(b))));
        assertThat(own).contains("a@example.test");
        assertThat(other).isEmpty();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private EmailDispatcher dispatcher(EmailTransport with) {
        NotificationProperties properties = new NotificationProperties(FROM, 20, Duration.ofMinutes(2), 100,
                Duration.ZERO, Duration.ofSeconds(5), Duration.ofMinutes(5));
        return new EmailDispatcher(repository, providers, Optional.of(with), tenantContext, transactionManager,
                events::add, clock, properties, new SimpleMeterRegistry());
    }

    private static SmtpTransport smtp() {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(SmtpMailpitIT.MAILPIT.getHost());
        sender.setPort(SmtpMailpitIT.MAILPIT.getMappedPort(SmtpMailpitIT.SMTP_PORT));
        sender.setDefaultEncoding("UTF-8");
        return new SmtpTransport(sender);
    }

    private static URI mailpit(String path) {
        return URI.create("http://" + SmtpMailpitIT.MAILPIT.getHost() + ":"
                + SmtpMailpitIT.MAILPIT.getMappedPort(SmtpMailpitIT.HTTP_PORT) + path);
    }

    private static DocumentContext get(HttpClient http, String path) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(mailpit(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("GET %s", path).isEqualTo(200);
        return JsonPath.parse(response.body());
    }

    private static DocumentContext awaitMessage(HttpClient http) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        DocumentContext list = get(http, "/api/v1/messages");
        while (list.read("$.total", Integer.class) < 1 && System.nanoTime() < deadline) {
            Thread.sleep(100);
            list = get(http, "/api/v1/messages");
        }
        assertThat(list.read("$.total", Integer.class)).isEqualTo(1);
        return list;
    }

    /** The coalesced confirmation is due 5 minutes after the last save (D-18); skip the wait. */
    private static void makeDue() throws Exception {
        update("UPDATE notification.email_message SET not_before = now() - interval '1 second' "
                + "WHERE status = 'PENDING'");
    }

    private UUID household(String path, String name, String email, String... guests) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", name);
        body.put("contactEmail", email);
        body.put("guests", java.util.Arrays.stream(guests).map(g -> Map.of("firstName", g)).toList());
        Response created = api.postJson(owner, path + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    /** "Add guest" (D-112): one guest, no display name, the guest's email as the contact email. */
    private UUID solo(String path, String first, String last, String email) throws Exception {
        Response created = api.postJson(owner, path + "/households", Map.of("contactEmail", email,
                "plusOneAllowance", 1, "guests", List.of(Map.of("firstName", first, "lastName", last, "email", email))));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        assertThat(created.text("displayName")).isEqualTo(first + " " + last);
        return created.id();
    }

    private void send(String path, UUID household) throws Exception {
        String invitation = api.get(owner, path + "/invitations?householdId=" + household).body().get("items").get(0)
                .get("id").asString();
        Response sent = api.postJson(owner, path + "/invitations/send", Map.of("invitationIds", List.of(invitation)),
                Map.of("Idempotency-Key", UUID.randomUUID().toString()));
        assertThat(sent.status()).as(String.valueOf(sent.body())).isEqualTo(202);
    }

    private static String token(String invitationText) {
        Matcher m = LINK.matcher(invitationText);
        assertThat(m.find()).as("the invitation carries the link").isTrue();
        return m.group(1);
    }

    private static String guestId(JsonNode page, String firstName) {
        for (JsonNode m : page.get("members")) {
            if (m.get("firstName").asString().equals(firstName)) {
                return m.get("guestId").asString();
            }
        }
        throw new AssertionError("no member " + firstName);
    }

    private static Map<String, Object> answer(String guestId, boolean attending, UUID meal, String notes) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("guestId", guestId);
        answer.put("attending", attending);
        if (meal != null) {
            answer.put("mealOptionId", meal);
        }
        if (notes != null) {
            answer.put("dietaryNotes", notes);
        }
        return answer;
    }

    /** GET the RSVP page ({@code body == null}) or PUT the answers, as the guest. */
    private Response rsvp(String token, Object body) throws Exception {
        var request = body == null
                ? MockMvcRequestBuilders.get("/api/v1/public/rsvp")
                : MockMvcRequestBuilders.put("/api/v1/public/rsvp").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body));
        request.header("Authorization", "Invitation " + token);
        String address = ip;
        request.with(r -> {
            r.setRemoteAddr(address);
            return r;
        });
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Response(response.getStatus(), content.isEmpty() ? null : json.readTree(content), response);
    }
}
