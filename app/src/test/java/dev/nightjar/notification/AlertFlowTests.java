package dev.nightjar.notification;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.monitor.CheckMethod;
import dev.nightjar.monitor.CheckOutcome;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** From check outcomes through incidents to Telegram messages, with real commits. */
@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
class AlertFlowTests {

	private static final long CHAT = 42;

	private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

	private static final TelegramStub telegram = createStub();

	@Autowired
	Monitors monitors;

	@Autowired
	OutboxSender sender;

	@Autowired
	TelegramUpdates updates;

	@Autowired
	TelegramLinks links;

	@Autowired
	CurrentUser currentUser;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transaction;

	@Autowired
	MockMvc mvc;

	private CheckTarget target;

	@DynamicPropertySource
	static void telegramProperties(DynamicPropertyRegistry registry) {
		registry.add("nightjar.telegram.api-url", telegram::url);
		registry.add("nightjar.telegram.token", () -> TelegramStub.TOKEN);
	}

	@BeforeEach
	void createLinkedMonitor() {
		telegram.reset();
		links.link(links.createToken(currentUser.id()).value(), CHAT);
		long id = jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Shop', 'https://example.com') RETURNING id")
			.param(currentUser.id())
			.query(Long.class)
			.single();
		target = new CheckTarget(id, "https://example.com", CheckMethod.GET, 10_000, 200, null, null);
	}

	/** Runs after the test's security context is cleared, so it cannot ask for the current user. */
	@AfterEach
	void cleanUp() {
		jdbc.sql("DELETE FROM monitors").update();
		jdbc.sql("DELETE FROM telegram_links").update();
		jdbc.sql("UPDATE users SET time_zone = 'UTC'").update();
	}

	@Test
	void tellsTheTimeInTheOwnersZone() {
		jdbc.sql("UPDATE users SET time_zone = 'Asia/Kolkata' WHERE id = ?").param(currentUser.id()).update();
		goDown();
		sender.sendDue();

		assertThat(telegram.sent.getFirst()).contains("2026-01-01 05:30:00 (Asia/Kolkata)");
	}

	@Test
	void alertsOncePerOutageAndOnRecovery() throws Exception {
		goDown();
		record(45, "Connection failed");
		sender.sendDue();
		sender.sendDue();

		assertThat(telegram.sent).hasSize(1);
		assertThat(telegram.sent.getFirst()).contains("\"chat_id\":42", "Shop is down", "Connection failed",
				"2026-01-01 00:00:00 (UTC)");

		record(3_725, null);
		sender.sendDue();

		assertThat(telegram.sent).hasSize(2);
		assertThat(telegram.sent.getLast()).contains("Shop is up again", "1h 2m 5s");
		mvc.perform(get("/api/v1/monitors/{id}/incidents", target.monitorId()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.incidents.length()").value(1))
			.andExpect(jsonPath("$.incidents[0].resolution").value("RECOVERED"))
			.andExpect(jsonPath("$.incidents[0].startedAt").value("2026-01-01T00:00:00Z"));
	}

	@Test
	void pausingCancelsTheIncidentSilently() throws Exception {
		goDown();
		sender.sendDue();

		mvc.perform(put("/api/v1/monitors/{id}", target.monitorId()).with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("""
				{"name": "Shop", "url": "https://example.com", "method": "GET", "intervalSec": 60,
				 "timeoutMs": 10000, "expectedStatus": 200, "enabled": false}""")).andExpect(status().isOk());
		sender.sendDue();

		assertThat(telegram.sent).hasSize(1);
		mvc.perform(get("/api/v1/monitors/{id}/incidents", target.monitorId()))
			.andExpect(jsonPath("$.incidents[0].resolution").value("CANCELLED"));
	}

	@Test
	void rollsBackAlertTogetherWithTheStatusChange() {
		transaction.executeWithoutResult(status -> {
			for (int i = 0; i < 3; i++) {
				monitors.recordOutcome(target, new CheckOutcome(START, "Connection failed"));
			}
			status.setRollbackOnly();
		});

		assertThat(outboxStatuses()).isEmpty();
	}

	@Test
	void waitsAsLongAsTelegramAsksAndKeepsTheOrder() {
		telegram.sendReplies.add("""
				{"ok":false,"error_code":429,"description":"Too Many Requests","parameters":{"retry_after":300}}""");
		goDown();
		sender.sendDue();
		record(60, null);
		sender.sendDue();

		// The recovery is due, but must not arrive before the outage it ends.
		assertThat(telegram.sent).isEmpty();
		assertThat(jdbc.sql("""
				SELECT next_attempt_at > now() + interval '4 minutes' FROM notification_outbox WHERE type = 'DOWN'
				""").query(Boolean.class).single()).isTrue();

		jdbc.sql("UPDATE notification_outbox SET next_attempt_at = now() - interval '1 second'").update();
		sender.sendDue();

		assertThat(telegram.sent).hasSize(2);
		assertThat(telegram.sent.getFirst()).contains("is down");
	}

	@Test
	void disconnectsUserWhoBlockedTheBot() {
		telegram.sendReplies.add("""
				{"ok":false,"error_code":403,"description":"Forbidden: bot was blocked by the user"}""");
		goDown();
		sender.sendDue();

		assertThat(outboxStatuses()).containsExactly("FAILED");
		assertThat(links.linkedAt(currentUser.id())).isEmpty();
	}

	@Test
	void retriesAfterUnreadableAnswer() {
		telegram.sendReplies.add("<html>Bad Gateway</html>");
		goDown();
		sender.sendDue();

		assertThat(outboxStatuses()).containsExactly("PENDING");
		assertThat(jdbc.sql("SELECT last_error FROM notification_outbox").query(String.class).single())
			.doesNotContain(TelegramStub.TOKEN);
	}

	@Test
	void createsNoAlertWithoutTelegram() {
		links.unlinkUser(currentUser.id());

		goDown();

		assertThat(outboxStatuses()).isEmpty();
	}

	@Test
	void linksChatThroughInvitationExactlyOnce() throws Exception {
		links.unlinkUser(currentUser.id());
		String response = mvc.perform(post("/api/v1/telegram/link").with(xsrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(response).contains("https://t.me/stub_bot?start=");
		String token = response.replaceAll(".*start=([\\w-]+).*", "$1");

		telegram.receive(1, CHAT, "/start " + token);
		updates.poll();
		mvc.perform(get("/api/v1/telegram")).andExpect(jsonPath("$.linked").value(true));

		telegram.receive(2, 666, "/start " + token);
		updates.poll();
		assertThat(telegram.sent.getLast()).contains("expired or was already used");

		telegram.receive(3, CHAT, "/stop");
		updates.poll();
		mvc.perform(get("/api/v1/telegram")).andExpect(jsonPath("$.linked").value(false));
	}

	@Test
	void rejectsExpiredToken() {
		links.unlinkUser(currentUser.id());
		String token = links.createToken(currentUser.id()).value();
		jdbc.sql("UPDATE telegram_link_tokens SET expires_at = now() - interval '1 second'").update();

		assertThat(links.link(token, CHAT)).isFalse();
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

	private List<String> outboxStatuses() {
		return jdbc.sql("SELECT status FROM notification_outbox").query(String.class).list();
	}

	private static TelegramStub createStub() {
		try {
			return new TelegramStub();
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
