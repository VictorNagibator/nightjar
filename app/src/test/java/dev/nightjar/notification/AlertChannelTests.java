package dev.nightjar.notification;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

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
import org.springframework.transaction.support.TransactionTemplate;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Alerts by email, with real commits and a mail stub. */
@SpringBootTest(properties = "nightjar.mail.base-url=https://nightjar.example.com")
@AutoConfigureMockMvc
@WithUser
@Import({ TestcontainersConfiguration.class, AlertChannelTests.Mail.class })
class AlertChannelTests {

	private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

	@Autowired
	Monitors monitors;

	@Autowired
	OutboxSender sender;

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

	private CheckTarget target;

	@BeforeEach
	void setUp() {
		mail.sent.clear();
		mail.failing = false;
		long id = jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Shop', 'https://example.com') RETURNING id")
			.param(currentUser.id())
			.query(Long.class)
			.single();
		target = new CheckTarget(id, "https://example.com", CheckMethod.GET, 10_000, 200);
	}

	@AfterEach
	void cleanUp() {
		jdbc.sql("DELETE FROM monitors").update();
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
	void setsChannelsUpOnThePage() throws Exception {
		mvc.perform(get("/settings"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Get an email at")));

		mvc.perform(post("/settings/email").with(xsrf()).header("HX-Request", "true").param("enabled", "true"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Turn off")));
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
