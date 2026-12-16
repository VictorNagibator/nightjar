package dev.nightjar.monitor;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.nightjar.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Commits for real, because the race between transactions is what is being tested. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class MonitorLimitTests {

	@Autowired
	MonitorService service;

	@Autowired
	JdbcClient jdbc;

	private long userId;

	@BeforeEach
	void fillUpToOneBelowLimit() {
		userId = jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('limit@example.com', '!') RETURNING id")
			.query(Long.class)
			.single();
		jdbc.sql("""
				INSERT INTO monitors (user_id, name, url)
				SELECT ?, 'Filler', 'https://example.com' FROM generate_series(1, 49)
				""").param(userId).update();
	}

	@AfterEach
	void deleteUser() {
		jdbc.sql("DELETE FROM users WHERE id = ?").param(userId).update();
	}

	@RepeatedTest(5)
	void concurrentCreationsCannotExceedTheLimit() throws Exception {
		var start = new CountDownLatch(1);
		Callable<Boolean> create = () -> {
			start.await();
			try {
				service.create(userId, new MonitorSettings("Race", "https://example.com", CheckMethod.GET, 60, 10_000,
						200, null, null, true));
				return true;
			}
			catch (MonitorLimitExceededException ex) {
				return false;
			}
		};
		try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
			List<Future<Boolean>> attempts = List.of(executor.submit(create), executor.submit(create),
					executor.submit(create), executor.submit(create));
			start.countDown();

			assertThat(attempts.stream().filter(MonitorLimitTests::succeeded)).hasSize(1);
		}
		assertThat(jdbc.sql("SELECT count(*) FROM monitors WHERE user_id = ?").param(userId).query(Long.class).single())
			.isEqualTo(50);
	}

	private static boolean succeeded(Future<Boolean> attempt) {
		try {
			return attempt.get();
		}
		catch (InterruptedException | ExecutionException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
