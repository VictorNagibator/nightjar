package dev.nightjar.checker;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import dev.nightjar.KafkaTestcontainersConfiguration;
import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.engine.CheckError;
import dev.nightjar.engine.CheckMessages;
import dev.nightjar.engine.CheckReport;
import dev.nightjar.engine.CheckRequest;
import dev.nightjar.engine.CheckResult;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;

/** The web application's side: checker services are played by the test. */
@SpringBootTest(properties = "nightjar.checks.transport=kafka")
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class })
@WithUser
class KafkaChecksTests {

	@Autowired
	CheckDispatcher dispatcher;

	@Autowired
	KafkaTemplate<String, String> kafka;

	@Autowired
	ConsumerFactory<String, String> consumers;

	@Autowired
	CurrentUser currentUser;

	@Autowired
	JdbcClient jdbc;

	@AfterEach
	void deleteMonitors() {
		jdbc.sql("DELETE FROM monitors").update();
	}

	@Test
	void sendsARequestForEachDueMonitor() throws Exception {
		long due = insertMonitor("now() - interval '1 minute'");
		insertMonitor("now() + interval '1 minute'");

		assertThat(dispatcher.dispatch()).isEqualTo(1);

		ConsumerRecord<String, String> sent = receiveRequest(due);
		CheckRequest request = CheckMessages.readRequest(sent.value());
		assertThat(request.url()).isEqualTo("https://example.com");
		assertThat(request.method()).isEqualTo("GET");
		assertThat(request.deadline()).isCloseTo(Instant.now().plusSeconds(30), within(Duration.ofSeconds(10)));
		// Claimed: not sent again until due again.
		assertThat(dispatcher.dispatch()).isZero();
	}

	@Test
	void storesEachReportOnce() {
		long id = insertMonitor("now() - interval '1 minute'");
		CheckRequest request = new CheckRequest(id, "https://example.com", "GET", 10_000, 200);
		Instant checkedAt = Instant.now().minusSeconds(5);
		CheckReport down = new CheckReport(request, CheckResult.failure(checkedAt, CheckError.CONNECT));

		report(CheckMessages.write(down));
		report("not a report");
		report(CheckMessages.write(down));
		report(CheckMessages.write(new CheckReport(request, CheckResult.response(checkedAt.plusSeconds(1), 200, 30,
				true))));

		// Reports of one monitor arrive in order, so the last one comes after the others.
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(results(id)).hasSize(2));
		assertThat(results(id)).containsExactly("CONNECT", "ok");
	}

	@Test
	void ignoresReportsForAnotherConfiguration() {
		long id = insertMonitor("now() - interval '1 minute'");
		CheckRequest stale = new CheckRequest(id, "https://example.org", "GET", 10_000, 200);
		CheckRequest current = new CheckRequest(id, "https://example.com", "GET", 10_000, 200);
		Instant checkedAt = Instant.now().minusSeconds(5);

		report(CheckMessages.write(new CheckReport(stale, CheckResult.failure(checkedAt, CheckError.DNS))));
		report(CheckMessages.write(new CheckReport(current, CheckResult.response(checkedAt.plusSeconds(1), 200, 30,
				true))));

		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(results(id)).containsExactly("ok"));
	}

	private void report(String message) {
		long id = jdbc.sql("SELECT max(id) FROM monitors").query(Long.class).single();
		kafka.send(CheckMessages.REPORTS, CheckMessages.key(id), message).join();
	}

	private ConsumerRecord<String, String> receiveRequest(long monitorId) {
		try (Consumer<String, String> consumer = consumers.createConsumer("test-" + UUID.randomUUID(), null)) {
			consumer.subscribe(List.of(CheckMessages.REQUESTS));
			long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
			while (System.nanoTime() < until) {
				for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
					if (record.key().equals(CheckMessages.key(monitorId))) {
						return record;
					}
				}
			}
		}
		throw new AssertionError("No request for monitor " + monitorId);
	}

	private List<String> results(long monitorId) {
		return jdbc.sql("""
				SELECT coalesce(error_type, 'ok') FROM check_results WHERE monitor_id = ? ORDER BY checked_at
				""").param(monitorId).query(String.class).list();
	}

	private long insertMonitor(String nextCheckAt) {
		return jdbc
			.sql("INSERT INTO monitors (user_id, name, url, next_check_at) VALUES (?, 'Test', 'https://example.com', "
					+ nextCheckAt + ") RETURNING id")
			.param(currentUser.id())
			.query(Long.class)
			.single();
	}

}
