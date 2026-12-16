package dev.nightjar.checker;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.engine.CertificateExpiry;
import dev.nightjar.engine.CheckResult;
import dev.nightjar.monitor.CheckMethod;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@WithUser
@Import(TestcontainersConfiguration.class)
@Transactional
class CheckHistoryTests {

	private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

	@Autowired
	CheckHistory history;

	@Autowired
	CurrentUser currentUser;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	EntityManager entityManager;

	private CheckTarget target;

	@BeforeEach
	void createMonitor() {
		long id = jdbc.sql("""
				INSERT INTO monitors (user_id, name, url, next_check_at)
				VALUES (?, 'Shop', 'https://example.com', ?) RETURNING id""")
			.params(currentUser.id(), OffsetDateTime.parse("2026-01-01T00:01:00Z"))
			.query(Long.class)
			.single();
		target = new CheckTarget(id, "https://example.com", CheckMethod.GET, 10_000, 200, null, null);
	}

	@Test
	void coversUntilTheNextCheckIsOverdue() {
		record(0);

		assertThat(coverage()).containsExactly(List.of(START, START.plusSeconds(120)));
	}

	@Test
	void endsTheCoverageOfTheCheckBefore() {
		record(0);
		record(60);
		// Stored late, perhaps by another instance: it must not overlap either neighbour.
		record(30);

		assertThat(coverage()).containsExactly(List.of(START, START.plusSeconds(30)),
				List.of(START.plusSeconds(30), START.plusSeconds(60)),
				List.of(START.plusSeconds(60), START.plusSeconds(120)));
	}

	@Test
	void handsTheCertificateToTheMonitor() {
		Instant expiresAt = START.plus(Duration.ofDays(5));
		history.record(target, CheckResult.response(START, 200, 50, true,
				new CertificateExpiry("shop.example.com", expiresAt)));
		// The monitor is an entity, written when the transaction would commit.
		entityManager.flush();

		assertThat(jdbc.sql("""
				SELECT certificate_host, certificate_expires_at, certificate_warned_days FROM monitors WHERE id = ?
				""").param(target.monitorId()).query((rs, _) -> List.of(rs.getString(1),
				rs.getObject(2, OffsetDateTime.class).toInstant(), rs.getInt(3))).single())
			.containsExactly("shop.example.com", expiresAt, 14);
	}

	private void record(int second) {
		history.record(target, CheckResult.response(START.plusSeconds(second), 200, 50, true));
	}

	private List<List<Instant>> coverage() {
		return jdbc.sql("SELECT checked_at, covers_until FROM check_results ORDER BY checked_at")
			.query((rs, _) -> List.of(rs.getObject(1, OffsetDateTime.class).toInstant(),
					rs.getObject(2, OffsetDateTime.class).toInstant()))
			.list();
	}

}
