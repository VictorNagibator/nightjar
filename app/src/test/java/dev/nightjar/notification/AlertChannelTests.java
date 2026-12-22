package dev.nightjar.notification;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.monitor.CheckMethod;
import dev.nightjar.monitor.CheckOutcome;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.monitor.TlsCertificate;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import static dev.nightjar.Xsrf.xsrf;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Alerts by email and to webhooks, with real commits, a mail stub and a receiving server. */
@SpringBootTest(properties = "nightjar.mail.base-url=https://nightjar.example.com")
@AutoConfigureMockMvc
@WithUser
@Import({ TestcontainersConfiguration.class, AlertChannelTests.Mail.class })
class AlertChannelTests {

	private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	Monitors monitors;

	@Autowired
	OutboxSender sender;

	@Autowired
	Outbox outbox;

	@Autowired
	CurrentUser currentUser;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transaction;

	@Autowired
	MockMvc mvc;

	@Autowired
	Mail mail;

	@Autowired
	WebhookPing ping;

	private final List<Request> received = new CopyOnWriteArrayList<>();

	private volatile int answer = 204;

	private HttpServer server;

	private CheckTarget target;

	@BeforeEach
	void setUp() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/hook", (exchange) -> {
			Map<String, String> headers = new java.util.HashMap<>();
			exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, values.getFirst()));
			received.add(new Request(headers,
					new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
			exchange.sendResponseHeaders(answer, -1);
			exchange.close();
		});
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.start();
		mail.sent.clear();
		mail.failing = false;
		ping.forgetAll();
		long id = jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Shop', 'https://example.com') RETURNING id")
			.param(currentUser.id())
			.query(Long.class)
			.single();
		target = new CheckTarget(id, "https://example.com", CheckMethod.GET, 10_000, 200, null, null);
	}

	@AfterEach
	void cleanUp() {
		server.stop(0);
		jdbc.sql("DELETE FROM monitors").update();
		jdbc.sql("DELETE FROM webhooks").update();
		jdbc.sql("DELETE FROM email_alerts").update();
	}

	@Test
	void sendsNothingToChannelsThatAreOff() {
		goDown();

		assertThat(jdbc.sql("SELECT count(*) FROM notification_outbox").query(Long.class).single()).isZero();
	}

	@Test
	void emailsOutagesAndRecoveries() throws Exception {
		mvc.perform(put("/api/v1/alerts/email").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"enabled\": true}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.enabled").value(true));

		goDown();
		sender.sendDue();
		record(65, null);
		sender.sendDue();

		assertThat(mail.sent).hasSize(2);
		SimpleMailMessage down = mail.sent.getFirst();
		assertThat(down.getTo()).containsExactly("user@example.com");
		assertThat(down.getSubject()).isEqualTo("Shop is down");
		assertThat(down.getText()).contains("https://example.com", "Reason: Connection failed",
				"Since: 2026-01-01 00:00:00 (UTC)", "Turn them off on the Alerts page")
			.doesNotContain("🔴");
		assertThat(mail.sent.getLast().getSubject()).isEqualTo("Shop is up again");
		assertThat(mail.sent.getLast().getText()).contains("Downtime: 1m 5s");
	}

	@Test
	void waitsForTheMailServer() throws Exception {
		mvc.perform(put("/api/v1/alerts/email").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"enabled\": true}"));
		mail.failing = true;

		goDown();
		sender.sendDue();

		assertThat(statusAndError()).containsExactly("PENDING The mail server did not take the email");
	}

	@Test
	void dropsQueuedEmailsOnceTurnedOff() throws Exception {
		mvc.perform(put("/api/v1/alerts/email").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"enabled\": true}"));
		goDown();
		mvc.perform(put("/api/v1/alerts/email").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"enabled\": false}")).andExpect(jsonPath("$.enabled").value(false));

		sender.sendDue();

		assertThat(mail.sent).isEmpty();
		assertThat(statusAndError()).containsExactly("FAILED Email alerts were turned off");
	}

	@Test
	void postsSignedEventsToTheWebhook() throws Exception {
		String secret = JSON.readTree(setWebhook(url("/hook")).andExpect(status().isOk())
			.andExpect(jsonPath("$.url").value(url("/hook")))
			.andExpect(jsonPath("$.secret").value(startsWith("njwh_")))
			.andReturn()
			.getResponse()
			.getContentAsString()).get("secret").asString();

		goDown();
		sender.sendDue();
		record(65, null);
		sender.sendDue();

		assertThat(received).hasSize(2);
		Request down = received.getFirst();
		assertThat(down.headers()).containsEntry("X-nightjar-event", "monitor.down");
		String timestamp = down.headers().get("X-nightjar-timestamp");
		assertThat(down.headers()).containsEntry("X-nightjar-signature",
				Webhooks.signature(secret, Long.parseLong(timestamp), down.body()));
		long outboxId = jdbc.sql("SELECT id FROM notification_outbox WHERE type = 'DOWN'").query(Long.class).single();
		assertThat(down.headers()).containsEntry("X-nightjar-delivery", String.valueOf(outboxId));
		JsonNode event = JSON.readTree(down.body());
		assertThat(event.get("event").asString()).isEqualTo("monitor.down");
		assertThat(event.get("monitor").get("id").asLong()).isEqualTo(target.monitorId());
		assertThat(event.get("monitor").get("name").asString()).isEqualTo("Shop");
		assertThat(event.get("cause").asString()).isEqualTo("Connection failed");
		assertThat(event.get("startedAt").asString()).isEqualTo("2026-01-01T00:00:00Z");
		assertThat(event.get("text").asString()).startsWith("Shop is down");

		JsonNode recovered = JSON.readTree(received.getLast().body());
		assertThat(recovered.get("event").asString()).isEqualTo("monitor.recovered");
		assertThat(recovered.get("downtimeSeconds").asLong()).isEqualTo(65);
		assertThat(statusAndError()).containsOnly("SENT null");
	}

	@Test
	void warnsOfAnExpiringCertificateOnEveryChannel() throws Exception {
		mvc.perform(put("/api/v1/alerts/email").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"enabled\": true}")).andExpect(status().isOk());
		setWebhook(url("/hook")).andExpect(status().isOk());
		Instant expiresAt = START.plus(Duration.ofDays(10)).plusSeconds(3_600);

		recordAnswer(0, new TlsCertificate("shop.example.com", expiresAt));
		recordAnswer(60, new TlsCertificate("shop.example.com", expiresAt));
		sender.sendDue();

		assertThat(mail.sent).singleElement().satisfies(message -> {
			assertThat(message.getSubject()).isEqualTo("Shop: TLS certificate expires in 10 days");
			assertThat(message.getText()).contains("https://example.com", "Host: shop.example.com",
					"Expires: 2026-01-11 01:00:00 (UTC)");
		});
		assertThat(received).singleElement().satisfies(request -> {
			assertThat(request.headers()).containsEntry("X-nightjar-event", "certificate.expiring");
			JsonNode event = JSON.readTree(request.body());
			assertThat(event.has("incidentId")).isFalse();
			assertThat(event.get("monitor").get("id").asLong()).isEqualTo(target.monitorId());
			assertThat(event.get("certificate").get("host").asString()).isEqualTo("shop.example.com");
			assertThat(event.get("certificate").get("expiresAt").asString()).isEqualTo("2026-01-11T01:00:00Z");
			assertThat(event.get("daysLeft").asLong()).isEqualTo(10);
		});
		assertThat(statusAndError()).containsOnly("SENT null");
	}

	@Test
	void dropsQueuedAlertsOfADeletedMonitor() {
		jdbc.sql("INSERT INTO email_alerts (user_id, enabled_at) VALUES (?, now())").param(currentUser.id()).update();
		recordAnswer(0, new TlsCertificate("shop.example.com", START.plus(Duration.ofDays(2))));

		jdbc.sql("DELETE FROM monitors WHERE id = ?").param(target.monitorId()).update();

		assertThat(jdbc.sql("SELECT count(*) FROM notification_outbox").query(Long.class).single()).isZero();
	}

	@Test
	void retriesAWebhookThatFailsAndGivesUpOnOneThatRefuses() throws Exception {
		setWebhook(url("/hook"));
		answer = 503;
		goDown();
		sender.sendDue();

		assertThat(statusAndError()).containsExactly("PENDING The webhook answered 503");
		assertThat(jdbc.sql("SELECT next_attempt_at > now() FROM notification_outbox").query(Boolean.class).single())
			.isTrue();
		mvc.perform(get("/settings")).andExpect(content().string(containsString("being retried")))
			.andExpect(content().string(containsString("The webhook answered 503")));

		answer = 404;
		jdbc.sql("UPDATE notification_outbox SET next_attempt_at = now() - interval '1 second'").update();
		sender.sendDue();

		assertThat(statusAndError()).containsExactly("FAILED The webhook answered 404");
	}

	/** Else users whose recovery waits for a failing alert would take the places of the others. */
	@Test
	void countsNoUserWhoseAlertsWaitForAnEarlierOne() throws Exception {
		// The request that sets the webhook signs the user out of this thread.
		long user = currentUser.id();
		setWebhook(url("/hook"));
		answer = 503;
		goDown();
		sender.sendDue();
		record(45, null);

		assertThat(statusAndError()).containsExactly("PENDING The webhook answered 503", "PENDING null");
		assertThat(outbox.usersWithDue(Channel.WEBHOOK)).isEmpty();

		jdbc.sql("UPDATE notification_outbox SET next_attempt_at = now() - interval '1 second'").update();
		assertThat(outbox.usersWithDue(Channel.WEBHOOK)).containsExactly(user);
	}

	@Test
	void aHangingWebhookHoldsUpNoOneElse() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch hanging = new CountDownLatch(1);
		server.createContext("/hang", (exchange) -> {
			hanging.countDown();
			try {
				release.await(8, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});
		setWebhook(url("/hang"));
		goDown();
		sender.sendWebhooks();
		assertThat(hanging.await(5, TimeUnit.SECONDS)).isTrue();

		long other = jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('other@example.com', '!') RETURNING id")
			.query(Long.class)
			.single();
		try {
			jdbc.sql("INSERT INTO webhooks (user_id, url, secret, created_at) VALUES (?, ?, 'secret', now())")
				.params(other, url("/hook"))
				.update();
			long id = jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Blog', 'https://example.com') RETURNING id")
				.param(other)
				.query(Long.class)
				.single();
			target = new CheckTarget(id, "https://example.com", CheckMethod.GET, 10_000, 200, null, null);
			goDown();
			sender.sendDue();

			assertThat(received).hasSize(1);
			release.countDown();
			await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(statusAndError()).containsOnly("SENT null"));
		}
		finally {
			release.countDown();
			jdbc.sql("DELETE FROM users WHERE id = ?").param(other).update();
		}
	}

	/** They pile up while the server is down, and would only confuse a day later. */
	@Test
	void doesNotSendAlertsThatWaitedForADay() throws Exception {
		setWebhook(url("/hook"));
		goDown();
		jdbc.sql("UPDATE notification_outbox SET created_at = now() - interval '25 hours'").update();

		sender.sendDue();

		assertThat(received).isEmpty();
		assertThat(statusAndError()).containsExactly("FAILED Waited for more than a day");
	}

	@Test
	void removesOldAlerts() throws Exception {
		setWebhook(url("/hook"));
		goDown();
		sender.sendDue();
		sender.prune();
		assertThat(statusAndError()).hasSize(1);

		jdbc.sql("UPDATE notification_outbox SET created_at = now() - interval '31 days'").update();
		sender.prune();
		assertThat(statusAndError()).isEmpty();
	}

	/** Webhooks are reached under the same rules as monitored sites. */
	@Test
	void refusesPrivateAddresses() throws Exception {
		setWebhook("http://10.0.0.1/hook");
		goDown();
		sender.sendDue();

		assertThat(statusAndError()).containsExactly("FAILED The address is not allowed: it is private or reserved");
	}

	@Test
	void sendsTestEventsNowAndThen() throws Exception {
		setWebhook(url("/hook"));

		mvc.perform(post("/api/v1/alerts/webhook/test").with(xsrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.delivered").value(true))
			.andExpect(jsonPath("$.status").value(204));
		assertThat(received.getFirst().headers()).containsEntry("X-nightjar-event", "test");

		mvc.perform(post("/api/v1/alerts/webhook/test").with(xsrf())).andExpect(status().isTooManyRequests());
		assertThat(received).hasSize(1);
	}

	@Test
	void managesTheWebhook() throws Exception {
		mvc.perform(get("/api/v1/alerts/webhook")).andExpect(status().isNotFound());
		setWebhook("ftp://example.com").andExpect(status().isBadRequest());
		setWebhook("https://user:pass@example.com").andExpect(status().isBadRequest());

		String first = secretOf(setWebhook("https://example.com/a"));
		String kept = secretOf(setWebhook("https://example.com/b"));
		assertThat(kept).isEqualTo(first);
		String rotated = secretOf(mvc.perform(post("/api/v1/alerts/webhook/secret").with(xsrf())));
		assertThat(rotated).isNotEqualTo(first).startsWith("njwh_");

		mvc.perform(delete("/api/v1/alerts/webhook").with(xsrf())).andExpect(status().isNoContent());
		mvc.perform(get("/api/v1/alerts/webhook")).andExpect(status().isNotFound());
	}

	@Test
	void setsChannelsUpOnThePage() throws Exception {
		mvc.perform(get("/settings"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Get an email at")))
			.andExpect(content().string(containsString("Add webhook")));

		mvc.perform(post("/settings/email").with(xsrf()).header("HX-Request", "true").param("enabled", "true"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Turn off")));

		mvc.perform(post("/settings/webhook").with(xsrf()).header("HX-Request", "true").param("url", "not a url"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("Enter an http or https address")));
		mvc.perform(post("/settings/webhook").with(xsrf()).header("HX-Request", "true").param("url", url("/hook")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("value=\"njwh_")));
		mvc.perform(post("/settings/webhook/test").with(xsrf()).header("HX-Request", "true"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Test event delivered: the webhook answered 204.")));
		mvc.perform(post("/settings/webhook/remove").with(xsrf()).header("HX-Request", "true"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Add webhook")));
	}

	private ResultActions setWebhook(String url) throws Exception {
		return mvc.perform(put("/api/v1/alerts/webhook").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"url\": \"" + url + "\"}"));
	}

	private static String secretOf(ResultActions result) throws Exception {
		return JSON.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
			.get("secret")
			.asString();
	}

	private String url(String path) {
		return "http://127.0.0.1:" + server.getAddress().getPort() + path;
	}

	private List<String> statusAndError() {
		return jdbc.sql("SELECT status || ' ' || coalesce(last_error, 'null') FROM notification_outbox ORDER BY id")
			.query(String.class)
			.list();
	}

	private void goDown() {
		record(0, "Connection failed");
		record(15, "Connection failed");
		record(30, "Connection failed");
	}

	private void record(int second, String failure) {
		transaction.executeWithoutResult(_ -> assertThat(
				monitors.recordOutcome(target, new CheckOutcome(START.plusSeconds(second), failure)))
			.isPresent());
	}

	private void recordAnswer(int second, TlsCertificate certificate) {
		transaction.executeWithoutResult(_ -> assertThat(monitors.recordOutcome(target,
				new CheckOutcome(START.plusSeconds(second), null, true, certificate)))
			.isPresent());
	}

	record Request(Map<String, String> headers, String body) {
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Mail {

		final List<SimpleMailMessage> sent = new CopyOnWriteArrayList<>();

		volatile boolean failing;

		@Bean
		MailSender mailSender() {
			return new MailSender() {

				@Override
				public void send(SimpleMailMessage... messages) {
					if (failing) {
						throw new MailSendException("Connection refused");
					}
					sent.addAll(List.of(messages));
				}

			};
		}

	}

}
