package com.weddingflow.notification.internal.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import com.weddingflow.notification.EmailDispatched;
import com.weddingflow.notification.EmailFailed;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.internal.persistence.EmailQueueRepository;
import com.weddingflow.notification.internal.transport.SmtpTransport;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;

/**
 * NTF-1 end to end: queue → claim → render → {@link SmtpTransport} → Mailpit (the same pinned
 * image as {@code compose.yaml}), checked through Mailpit's HTTP API. Asserts that the message
 * arrives once with the right headers (From, To, Reply-To, UTF-8 subject, the stable
 * {@code Message-ID}, {@code Auto-Submitted}), that user text in the HTML part arrives escaped,
 * and that an unreachable SMTP server is a transient failure.
 */
class SmtpMailpitIT extends AbstractPostgresIT {

    /** Same tag as compose.yaml (ADR-002). */
    private static final String MAILPIT_IMAGE = "axllent/mailpit:v1.35.1";
    static final int SMTP_PORT = 1025;
    static final int HTTP_PORT = 8025;
    private static final String FROM = "WeddingFlow <no-reply@weddingflow.invalid>";

    @SuppressWarnings("resource") // lives for the JVM; Testcontainers' reaper removes it
    static final GenericContainer<?> MAILPIT = startMailpit();

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Autowired
    OutboundEmails outboundEmails;

    @Autowired
    EmailQueueRepository repository;

    @Autowired
    TenantContext tenantContext;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    Clock clock;

    private final List<Object> events = new CopyOnWriteArrayList<>();
    private StubContentProvider provider;

    private static GenericContainer<?> startMailpit() {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(MAILPIT_IMAGE))
                .withExposedPorts(SMTP_PORT, HTTP_PORT)
                .waitingFor(Wait.forHttp("/readyz").forPort(HTTP_PORT).withStartupTimeout(Duration.ofSeconds(60)));
        container.start();
        return container;
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection su = PostgresTestContainer.connectAsSuperuser(); Statement st = su.createStatement()) {
            st.execute("DELETE FROM notification.email_message");
        }
        HTTP.send(HttpRequest.newBuilder(mailpit("/api/v1/messages")).DELETE().build(),
                HttpResponse.BodyHandlers.discarding());
        events.clear();
        provider = new StubContentProvider(tenantContext);
    }

    @Test
    void aQueuedEmailArrivesInMailpitWithEscapedContentAndTheRightHeaders() throws Exception {
        WeddingId wedding = WeddingId.of(UUID.randomUUID());
        UUID invite = UUID.randomUUID();
        String hostileName = "<script>alert(1)</script> & \"Ruth\"";
        provider.answer(invite, new RenderOutcome.Render(
                "הזמנה לחתונה — Wedding invitation",
                "Hello " + hostileName + ", you are invited.",
                "<p>Hello " + HtmlUtils.htmlEscape(hostileName) + ", you are invited.</p>",
                Optional.of("couple@example.test")));
        enqueue(new EmailRequest.Keyed(wedding, EmailKind.MEMBER_INVITE, invite, "co-owner@example.test",
                Locale.of("he"), "invite:" + invite, OptionalLong.empty(), Optional.empty()));

        assertThat(dispatcher(SMTP_PORT).dispatchDue()).isEqualTo(1);

        UUID messageId = UUID.fromString(single("SELECT id::text FROM notification.email_message"));
        assertThat(single("SELECT status || ' ' || provider_message_id FROM notification.email_message"))
                .isEqualTo("SENT <wf-email-" + messageId + "@weddingflow.invalid>");
        assertThat(events).singleElement().isInstanceOf(EmailDispatched.class);

        DocumentContext list = awaitMessages(1);
        assertThat(list.read("$.total", Integer.class)).isEqualTo(1);
        String id = list.read("$.messages[0].ID", String.class);

        DocumentContext message = get("/api/v1/message/" + id);
        assertThat(message.read("$.MessageID", String.class)).isEqualTo("wf-email-" + messageId + "@weddingflow.invalid");
        assertThat(message.read("$.From.Address", String.class)).isEqualTo("no-reply@weddingflow.invalid");
        assertThat(message.read("$.From.Name", String.class)).isEqualTo("WeddingFlow");
        assertThat(message.read("$.To[*].Address", List.class)).containsExactly("co-owner@example.test");
        assertThat(message.read("$.Cc", List.class)).isNullOrEmpty();
        assertThat(message.read("$.Bcc", List.class)).isNullOrEmpty();
        assertThat(message.read("$.ReplyTo[*].Address", List.class)).containsExactly("couple@example.test");
        assertThat(message.read("$.Subject", String.class)).isEqualTo("הזמנה לחתונה — Wedding invitation");
        assertThat(message.read("$.HTML", String.class))
                .contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; &quot;Ruth&quot;")
                .doesNotContain("<script>");
        assertThat(message.read("$.Text", String.class)).contains("Hello " + hostileName);

        Map<String, List<String>> headers = get("/api/v1/message/" + id + "/headers").json();
        assertThat(headers.get("Auto-Submitted")).containsExactly("auto-generated");
        assertThat(headers.get("Content-Type").getFirst()).startsWith("multipart/alternative");
    }

    @Test
    void anUnreachableSmtpServerIsATransientFailure() throws Exception {
        WeddingId wedding = WeddingId.of(UUID.randomUUID());
        UUID invite = UUID.randomUUID();
        enqueue(new EmailRequest.Keyed(wedding, EmailKind.MEMBER_INVITE, invite, "co-owner@example.test",
                Locale.ENGLISH, "invite:" + invite, OptionalLong.empty(), Optional.empty()));

        // A local port nothing listens on: connection refused.
        dispatcher(-1).dispatchDue();

        assertThat(single("SELECT status || ' ' || attempts || ' ' || last_error_code FROM notification.email_message"))
                .isEqualTo("PENDING 1 SMTP_CONNECT");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.permanent()).isFalse();
            assertThat(e.reasonCode()).isEmpty();
        });
        assertThat(get("/api/v1/messages").read("$.total", Integer.class)).isZero();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** {@code containerPort = -1}: a local port with nothing listening. */
    private EmailDispatcher dispatcher(int containerPort) throws IOException {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        if (containerPort < 0) {
            sender.setHost("localhost");
            try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
                sender.setPort(free.getLocalPort());
            }
        } else {
            sender.setHost(MAILPIT.getHost());
            sender.setPort(MAILPIT.getMappedPort(containerPort));
        }
        sender.setDefaultEncoding("UTF-8");
        sender.getJavaMailProperties().put("mail.smtp.connectiontimeout", "5000");
        sender.getJavaMailProperties().put("mail.smtp.timeout", "10000");
        NotificationProperties properties = new NotificationProperties(FROM, 20, Duration.ofMinutes(2), 100,
                Duration.ZERO, Duration.ofSeconds(5), Duration.ofMinutes(5));
        return new EmailDispatcher(repository, List.of(provider), Optional.of(new SmtpTransport(sender)), tenantContext,
                transactionManager, events::add, clock, properties, new SimpleMeterRegistry());
    }

    private void enqueue(EmailRequest request) {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        tenantContext.callAs(request.weddingId(), () -> transactions.execute(status -> outboundEmails.enqueue(request)));
    }

    private static URI mailpit(String path) {
        return URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(HTTP_PORT) + path);
    }

    private static DocumentContext get(String path) throws IOException, InterruptedException {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(mailpit(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("GET %s", path).isEqualTo(200);
        return JsonPath.parse(response.body());
    }

    private static DocumentContext awaitMessages(int count) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        DocumentContext list = get("/api/v1/messages");
        while (list.read("$.total", Integer.class) < count && System.nanoTime() < deadline) {
            Thread.sleep(100);
            list = get("/api/v1/messages");
        }
        return list;
    }

    private static String single(String sql) throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            String value = rs.getString(1);
            assertThat(rs.next()).isFalse();
            return value;
        }
    }
}
