package dev.nightjar.checker;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.engine.CheckError;
import dev.nightjar.engine.CheckResult;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static dev.nightjar.Xsrf.xsrf;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Commits for real, because locks and background threads are what is being tested. */
@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
class CheckerIntegrationTests {

	@Autowired
	Monitors monitors;

	@Autowired
	CheckScheduler scheduler;

	@Autowired
	CheckHistory history;

	@Autowired
	CurrentUser currentUser;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transaction;

	@Autowired
	MockMvc mvc;

	@AfterEach
	void deleteMonitors() {
		jdbc.sql("DELETE FROM monitors").update();
	}

	@Test
	void concurrentInstancesClaimDifferentMonitors() {
		long first = insertMonitor("https://example.com", "now() - interval '2 minutes'");
		long second = insertMonitor("https://example.com", "now() - interval '1 minute'");

		transaction.executeWithoutResult(_ -> {
			assertThat(ids(monitors.claimDue(1))).containsExactly(first);

			// Another instance, while the first claim is still uncommitted.
			List<CheckTarget> other = CompletableFuture.supplyAsync(() -> monitors.claimDue(10))
				.orTimeout(10, TimeUnit.SECONDS)
				.join();
			assertThat(ids(other)).containsExactly(second);
		});

		assertThat(monitors.claimDue(10)).isEmpty();
	}

	@Test
	void claimsOnlyDueAndEnabledMonitors() {
		insertMonitor("https://example.com", "now() + interval '1 minute'");
		long paused = insertMonitor("https://example.com", "now() - interval '1 minute'");
		jdbc.sql("UPDATE monitors SET enabled = false WHERE id = ?").param(paused).update();

		assertThat(monitors.claimDue(10)).isEmpty();
	}

	/** The result may never come: the instance died, or our network was down. */
	@Test
	void claimsAMonitorWithALongIntervalForMinutesOnly() {
		long id = insertMonitor("https://example.com", "now() - interval '1 second'");
		jdbc.sql("UPDATE monitors SET interval_sec = 86400 WHERE id = ?").param(id).update();

		CheckTarget target = monitors.claimDue(1).getFirst();
		assertThat(nextCheckWithin(id, "6 minutes")).isTrue();

		history.record(target, CheckResult.response(Instant.now(), 200, 10, true, null));
		assertThat(nextCheckWithin(id, "23 hours")).isFalse();
	}

	@Test
	void pollChecksDueMonitorAndStoresResult() throws Exception {
		HttpServer server = startServer();
		try {
			long id = insertMonitor("http://127.0.0.1:" + server.getAddress().getPort(), "now() - interval '1 second'");

			scheduler.poll();

			await().atMost(Duration.ofSeconds(10)).until(() -> countResults(id) == 1);
			mvc.perform(get("/api/v1/monitors/{id}/checks", id))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.checks[0].success").value(true))
				.andExpect(jsonPath("$.checks[0].httpStatus").value(200))
				.andExpect(jsonPath("$.nextBefore").isEmpty());
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void checksTheTextsOfTheResponse() throws Exception {
		HttpServer server = startServer();
		try {
			long id = insertMonitor("http://127.0.0.1:" + server.getAddress().getPort(), "now() - interval '1 second'");
			jdbc.sql("UPDATE monitors SET expected_text = 'Welcome', forbidden_text = 'Error' WHERE id = ?")
				.param(id)
				.update();

			assertThat(monitors.claimDue(1).getFirst())
				.extracting(CheckTarget::expectedText, CheckTarget::forbiddenText)
				.containsExactly("Welcome", "Error");
			jdbc.sql("UPDATE monitors SET next_check_at = now() - interval '1 second' WHERE id = ?").param(id).update();

			scheduler.poll();

			await().atMost(Duration.ofSeconds(10)).until(() -> countResults(id) == 1);
			mvc.perform(get("/api/v1/monitors/{id}/checks", id))
				.andExpect(jsonPath("$.checks[0].success").value(false))
				.andExpect(jsonPath("$.checks[0].httpStatus").value(200))
				.andExpect(jsonPath("$.checks[0].errorType").value("TEXT_MISSING"));
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void requestsAnAddressOutsideAsciiAsABrowserDoes() throws Exception {
		List<String> paths = new CopyOnWriteArrayList<>();
		HttpServer server = startServer();
		server.createContext("/wiki/", (exchange) -> {
			paths.add(exchange.getRequestURI().getPath());
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		try {
			long id = insertMonitor("http://127.0.0.1:" + server.getAddress().getPort() + "/wiki/Тест",
					"now() - interval '1 second'");

			scheduler.poll();

			await().atMost(Duration.ofSeconds(10)).until(() -> countResults(id) == 1);
			assertThat(paths).containsExactly("/wiki/Тест");
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void discardsResultIfMonitorChangedMeanwhile() {
		long id = insertMonitor("https://example.com", "now() - interval '1 second'");
		CheckTarget target = monitors.claimDue(1).getFirst();
		CheckResult result = CheckResult.failure(Instant.now(), CheckError.TIMEOUT);

		jdbc.sql("UPDATE monitors SET url = 'https://example.org' WHERE id = ?").param(id).update();
		history.record(target, result);
		assertThat(countResults(id)).isZero();

		jdbc.sql("DELETE FROM monitors WHERE id = ?").param(id).update();
		history.record(target, result);
		assertThat(countResults(id)).isZero();
	}

	/**
	 * Kafka may hand the same report to two consumers at once, after a rebalance. It must
	 * count once: twice would hasten an outage and cover the same time twice.
	 */
	@Test
	void storesAReportDeliveredTwiceAtOnceOnlyOnce() {
		long id = insertMonitor("https://example.com", "now() - interval '1 second'");
		CheckTarget target = monitors.claimDue(1).getFirst();
		CheckResult result = CheckResult.failure(Instant.now().truncatedTo(ChronoUnit.MICROS), CheckError.TIMEOUT);

		List<CompletableFuture<Void>> deliveries = new ArrayList<>();
		transaction.executeWithoutResult(_ -> {
			// Holds both deliveries at the monitor's lock until each is waiting there.
			jdbc.sql("SELECT id FROM monitors WHERE id = ? FOR UPDATE").param(id).query(Long.class).single();
			for (int i = 0; i < 2; i++) {
				deliveries.add(CompletableFuture.runAsync(() -> history.record(target, result)));
			}
			await().atMost(Duration.ofSeconds(10)).until(() -> waitingForLocks() >= 2);
		});
		CompletableFuture.allOf(deliveries.toArray(CompletableFuture[]::new)).orTimeout(10, TimeUnit.SECONDS).join();

		assertThat(countResults(id)).isEqualTo(1);
		assertThat(jdbc.sql("SELECT consecutive_failures FROM monitors WHERE id = ?").param(id).query(Integer.class)
			.single()).isEqualTo(1);
	}

	/** Time while the monitor is paused is not watched, even if the last check said so. */
	@Test
	void pausingEndsTheCoverageOfTheLastResult() throws Exception {
		long id = insertMonitor("https://example.com", "now() - interval '1 second'");
		jdbc.sql("UPDATE monitors SET interval_sec = 3600 WHERE id = ?").param(id).update();
		CheckTarget target = monitors.claimDue(1).getFirst();
		history.record(target, CheckResult.response(Instant.now().minusSeconds(60), 200, 50, true));

		mvc.perform(post("/monitors/{id}/pause", id).with(xsrf())).andExpect(status().isNoContent());

		Instant coversUntil = jdbc.sql("SELECT covers_until FROM check_results WHERE monitor_id = ?")
			.param(id)
			.query((rs, _) -> rs.getObject(1, OffsetDateTime.class).toInstant())
			.single();
		assertThat(coversUntil).isBetween(Instant.now().minusSeconds(10), Instant.now());
	}

	@Test
	void pagesThroughHistoryNewestFirst() throws Exception {
		long id = insertMonitor("https://example.com", "now() - interval '1 second'");
		CheckTarget target = monitors.claimDue(1).getFirst();
		Instant start = Instant.parse("2026-01-01T00:00:00Z");
		for (int minute = 0; minute < 3; minute++) {
			history.record(target, CheckResult.response(start.plusSeconds(60L * minute), 200, minute, true));
		}

		mvc.perform(get("/api/v1/monitors/{id}/checks", id).param("limit", "2"))
			.andExpect(jsonPath("$.checks[0].latencyMs").value(2))
			.andExpect(jsonPath("$.checks[1].latencyMs").value(1))
			.andExpect(jsonPath("$.nextBefore").value("2026-01-01T00:01:00Z"));
		mvc.perform(get("/api/v1/monitors/{id}/checks", id).param("limit", "2").param("before", "2026-01-01T00:01:00Z"))
			.andExpect(jsonPath("$.checks.length()").value(1))
			.andExpect(jsonPath("$.checks[0].latencyMs").value(0))
			.andExpect(jsonPath("$.nextBefore").isEmpty());
	}

	@Test
	void toleratesExtremeCursorsAndHidesUnknownMonitors() throws Exception {
		long id = insertMonitor("https://example.com", "now()");

		for (Instant before : List.of(Instant.MIN, Instant.MAX)) {
			mvc.perform(get("/api/v1/monitors/{id}/checks", id).param("before", before.toString()))
				.andExpect(status().isOk());
		}
		mvc.perform(get("/api/v1/monitors/{id}/checks", id + 1)).andExpect(status().isNotFound());
	}

	private long insertMonitor(String url, String nextCheckAt) {
		return jdbc
			.sql("INSERT INTO monitors (user_id, name, url, next_check_at) VALUES (?, 'Test', ?, " + nextCheckAt
					+ ") RETURNING id")
			.params(currentUser.id(), url)
			.query(Long.class)
			.single();
	}

	private boolean nextCheckWithin(long id, String interval) {
		return jdbc.sql("SELECT next_check_at < now() + ?::interval FROM monitors WHERE id = ?")
			.params(interval, id)
			.query(Boolean.class)
			.single();
	}

	private long waitingForLocks() {
		return jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'")
			.query(Long.class)
			.single();
	}

	private long countResults(long monitorId) {
		return jdbc.sql("SELECT count(*) FROM check_results WHERE monitor_id = ?")
			.param(monitorId)
			.query(Long.class)
			.single();
	}

	private static List<Long> ids(List<CheckTarget> targets) {
		return targets.stream().map(CheckTarget::monitorId).toList();
	}

	private static HttpServer startServer() throws IOException {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		server.start();
		return server;
	}

}
