package dev.nightjar.monitor;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class MonitorTests {

	private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

	private static final Instant NEXT_CHECK = CREATED.plusSeconds(3_600);

	private static final Instant NOW = CREATED.plusSeconds(10);

	@Test
	void startsPendingAndDueImmediately() {
		Monitor monitor = new Monitor(1, settings("https://example.com", 3_600, true), CREATED);

		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.PENDING);
		assertThat(monitor.getNextCheckAt()).isEqualTo(CREATED);
	}

	@Test
	void startsOverWhenTargetChanges() {
		Monitor monitor = checkedMonitor(true);

		monitor.update(settings("https://example.org", 3_600, true), NOW);

		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.PENDING);
		assertThat(monitor.getNextCheckAt()).isEqualTo(NOW);
	}

	@Test
	void startsOverWhenResumed() {
		Monitor monitor = checkedMonitor(false);

		monitor.update(settings("https://example.com", 3_600, true), NOW);

		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.PENDING);
		assertThat(monitor.getNextCheckAt()).isEqualTo(NOW);
	}

	@Test
	void keepsStateAndScheduleWhenNothingRelevantChanges() {
		Monitor monitor = checkedMonitor(true);

		monitor.update(settings("https://example.com", 3_600, true), NOW);

		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.UP);
		assertThat(monitor.getNextCheckAt()).isEqualTo(NEXT_CHECK);
		assertThat(monitor.getUpdatedAt()).isEqualTo(NOW);
	}

	@Test
	void bringsNextCheckForwardWhenIntervalShrinks() {
		Monitor monitor = checkedMonitor(true);

		monitor.update(settings("https://example.com", 60, true), NOW);

		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.UP);
		assertThat(monitor.getNextCheckAt()).isEqualTo(NOW.plusSeconds(60));
	}

	@Test
	void startsOverWhenPaused() {
		Monitor monitor = checkedMonitor(true);

		assertThat(monitor.update(settings("https://example.com", 3_600, false), NOW))
			.containsInstanceOf(MonitorEvent.Restarted.class);
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.PENDING);
	}

	@Test
	void goesDownOnlyAfterSeveralFailuresInARow() {
		Monitor monitor = checkedMonitor(true);

		assertThat(monitor.recordCheck(failureAt(NOW), NOW)).isEmpty();
		assertThat(monitor.getNextCheckAt()).isEqualTo(NOW.plusSeconds(15));
		assertThat(monitor.recordCheck(failureAt(NOW.plusSeconds(15)), NOW.plusSeconds(15))).isEmpty();
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.UP);

		assertThat(monitor.recordCheck(failureAt(NOW.plusSeconds(30)), NOW.plusSeconds(30)))
			.hasValueSatisfying(event -> assertThat(event).isInstanceOfSatisfying(MonitorEvent.WentDown.class,
					down -> assertThat(down.since()).isEqualTo(NOW)));
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.DOWN);
		assertThat(monitor.recordCheck(failureAt(NOW.plusSeconds(90)), NOW.plusSeconds(90))).isEmpty();
	}

	@Test
	void successResetsTheFailureStreak() {
		Monitor monitor = checkedMonitor(true);

		for (int i = 0; i < 5; i++) {
			assertThat(monitor.recordCheck(failureAt(NOW), NOW)).isEmpty();
			assertThat(monitor.recordCheck(failureAt(NOW), NOW)).isEmpty();
			assertThat(monitor.recordCheck(new CheckOutcome(NOW, null), NOW)).isEmpty();
		}
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.UP);
	}

	@Test
	void recoversOnFirstSuccess() {
		Monitor monitor = checkedMonitor(true);
		ReflectionTestUtils.setField(monitor, "status", MonitorStatus.DOWN);

		assertThat(monitor.recordCheck(new CheckOutcome(NOW, null), NOW))
			.containsInstanceOf(MonitorEvent.Recovered.class);
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.UP);
	}

	private static CheckOutcome failureAt(Instant time) {
		return new CheckOutcome(time, "Connection failed");
	}

	private static Monitor checkedMonitor(boolean enabled) {
		Monitor monitor = new Monitor(1, settings("https://example.com", 3_600, enabled), CREATED);
		ReflectionTestUtils.setField(monitor, "id", 1L);
		ReflectionTestUtils.setField(monitor, "status", MonitorStatus.UP);
		ReflectionTestUtils.setField(monitor, "nextCheckAt", NEXT_CHECK);
		return monitor;
	}

	private static MonitorSettings settings(String url, int intervalSec, boolean enabled) {
		return new MonitorSettings("Example", url, CheckMethod.GET, intervalSec, 10_000, 200, enabled);
	}

}
