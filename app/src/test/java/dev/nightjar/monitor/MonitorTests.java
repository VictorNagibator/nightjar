package dev.nightjar.monitor;

import java.time.Duration;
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
	void startsOverWhenTheTextsChange() {
		Monitor monitor = checkedMonitor(true);

		monitor.update(texts("Welcome", null), NOW);
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.PENDING);

		ReflectionTestUtils.setField(monitor, "status", MonitorStatus.UP);
		monitor.update(texts("Welcome", "Error"), NOW);
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.PENDING);
	}

	@Test
	void treatsBlankTextsAsNone() {
		Monitor monitor = checkedMonitor(true);

		monitor.update(texts(" ", ""), NOW);

		assertThat(monitor.getExpectedText()).isNull();
		assertThat(monitor.getForbiddenText()).isNull();
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.UP);
	}

	@Test
	void ignoresResultsOfChecksForOtherTexts() {
		Monitor monitor = new Monitor(1, texts("Welcome", null), CREATED);
		ReflectionTestUtils.setField(monitor, "id", 1L);

		assertThat(monitor.matches(new CheckTarget(1, "https://example.com", CheckMethod.GET, 10_000, 200,
				"Welcome", null))).isTrue();
		assertThat(monitor.matches(new CheckTarget(1, "https://example.com", CheckMethod.GET, 10_000, 200,
				null, null))).isFalse();
		assertThat(monitor.matches(new CheckTarget(1, "https://example.com", CheckMethod.GET, 10_000, 200,
				"Welcome", "Error"))).isFalse();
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
			.singleElement()
			.isInstanceOfSatisfying(MonitorEvent.WentDown.class, down -> assertThat(down.since()).isEqualTo(NOW));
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

		assertThat(monitor.recordCheck(new CheckOutcome(NOW, null), NOW)).singleElement()
			.isInstanceOf(MonitorEvent.Recovered.class);
		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.UP);
	}

	/** The claim planned the next check early, in case no result would come. */
	@Test
	void waitsItsWholeIntervalAfterAResult() {
		Monitor monitor = checkedMonitor(true);
		ReflectionTestUtils.setField(monitor, "nextCheckAt", NOW.plus(Monitor.RETRY_DELAY));

		monitor.recordCheck(new CheckOutcome(NOW, null), NOW.plusSeconds(5));

		assertThat(monitor.getNextCheckAt()).isEqualTo(NOW.plusSeconds(3_600));
	}

	@Test
	void isCheckedEveryMinuteWhileDown() {
		Monitor monitor = checkedMonitor(true);
		for (int i = 0; i < Monitor.FAILURES_UNTIL_DOWN; i++) {
			ReflectionTestUtils.setField(monitor, "nextCheckAt", NEXT_CHECK);
			monitor.recordCheck(failureAt(NOW), NOW);
		}

		assertThat(monitor.getStatus()).isEqualTo(MonitorStatus.DOWN);
		assertThat(monitor.getNextCheckAt()).isEqualTo(NOW.plus(Monitor.DOWN_DELAY));

		ReflectionTestUtils.setField(monitor, "nextCheckAt", NEXT_CHECK);
		monitor.recordCheck(failureAt(NOW), NOW);
		assertThat(monitor.getNextCheckAt()).isEqualTo(NOW.plus(Monitor.DOWN_DELAY));
	}

	@Test
	void keepsTheCertificateOfTheLatestAnswer() {
		Monitor monitor = checkedMonitor(true);
		TlsCertificate certificate = new TlsCertificate("example.com", NOW.plus(Duration.ofDays(90)));

		assertThat(monitor.recordCheck(answer(NOW, certificate), NOW)).isEmpty();
		assertThat(monitor.getCertificate()).isEqualTo(certificate);
		assertThat(monitor.isCertificateExpiring()).isFalse();

		// No answer says nothing about the certificate; an answer without TLS does.
		monitor.recordCheck(failureAt(NOW), NOW);
		assertThat(monitor.getCertificate()).isEqualTo(certificate);
		monitor.recordCheck(new CheckOutcome(NOW, "Unexpected HTTP status 500", true, null), NOW);
		assertThat(monitor.getCertificate()).isNull();
	}

	@Test
	void warnsOnceAtEachThreshold() {
		Monitor monitor = checkedMonitor(true);
		TlsCertificate certificate = new TlsCertificate("example.com", NOW.plus(Duration.ofDays(20)));

		assertThat(monitor.recordCheck(answer(NOW, certificate), NOW)).isEmpty();
		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(6)), certificate), NOW)).singleElement()
			.isInstanceOfSatisfying(MonitorEvent.CertificateExpiring.class,
					warning -> assertThat(warning.certificate()).isEqualTo(certificate));
		assertThat(monitor.isCertificateExpiring()).isTrue();
		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(7)), certificate), NOW)).isEmpty();
		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(17)), certificate), NOW)).singleElement()
			.isInstanceOf(MonitorEvent.CertificateExpiring.class);
		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(18)), certificate), NOW)).isEmpty();
	}

	@Test
	void warnsOnlyOnceAboutACertificateFirstSeenCloseToItsEnd() {
		Monitor monitor = checkedMonitor(true);
		TlsCertificate certificate = new TlsCertificate("example.com", NOW.plus(Duration.ofDays(2)));

		assertThat(monitor.recordCheck(answer(NOW, certificate), NOW)).hasSize(1);
		assertThat(monitor.recordCheck(answer(NOW.plusSeconds(60), certificate), NOW)).isEmpty();
	}

	@Test
	void startsOverWithARenewedCertificate() {
		Monitor monitor = checkedMonitor(true);
		monitor.recordCheck(answer(NOW, new TlsCertificate("example.com", NOW.plus(Duration.ofDays(10)))), NOW);
		TlsCertificate renewed = new TlsCertificate("example.com", NOW.plus(Duration.ofDays(100)));

		assertThat(monitor.recordCheck(answer(NOW, renewed), NOW)).isEmpty();
		assertThat(monitor.getCertificate()).isEqualTo(renewed);
		assertThat(monitor.isCertificateExpiring()).isFalse();
	}

	/** One of two servers behind the address was not renewed. */
	@Test
	void warnsOnceWhenServersPresentDifferentCertificates() {
		Monitor monitor = checkedMonitor(true);
		TlsCertificate old = new TlsCertificate("example.com", NOW.plus(Duration.ofDays(10)));
		TlsCertificate renewed = new TlsCertificate("example.com", NOW.plus(Duration.ofDays(80)));

		assertThat(monitor.recordCheck(answer(NOW, old), NOW)).hasSize(1);
		for (int i = 0; i < 3; i++) {
			assertThat(monitor.recordCheck(answer(NOW, renewed), NOW)).isEmpty();
			assertThat(monitor.isCertificateExpiring()).isFalse();
			assertThat(monitor.recordCheck(answer(NOW, old), NOW)).isEmpty();
			assertThat(monitor.isCertificateExpiring()).isTrue();
		}
		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(8)), old), NOW)).hasSize(1);
	}

	@Test
	void warnsAboutTheRenewedCertificateInItsTurn() {
		Monitor monitor = checkedMonitor(true);
		monitor.recordCheck(answer(NOW, new TlsCertificate("example.com", NOW.plus(Duration.ofDays(2)))), NOW);
		TlsCertificate renewed = new TlsCertificate("example.com", NOW.plus(Duration.ofDays(90)));

		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(1)), renewed), NOW)).isEmpty();
		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(77)), renewed), NOW)).hasSize(1);
		assertThat(monitor.recordCheck(answer(NOW.plus(Duration.ofDays(88)), renewed), NOW)).hasSize(1);
	}

	@Test
	void reportsAWarningTogetherWithARecovery() {
		Monitor monitor = checkedMonitor(true);
		ReflectionTestUtils.setField(monitor, "status", MonitorStatus.DOWN);

		assertThat(monitor.recordCheck(answer(NOW, new TlsCertificate("example.com", NOW.plusSeconds(3_600))), NOW))
			.hasExactlyElementsOfTypes(MonitorEvent.Recovered.class, MonitorEvent.CertificateExpiring.class);
	}

	@Test
	void forgetsTheCertificateOfAnotherAddress() {
		Monitor monitor = checkedMonitor(true);
		monitor.recordCheck(answer(NOW, new TlsCertificate("example.com", NOW.plus(Duration.ofDays(10)))), NOW);

		monitor.update(settings("https://example.com", 60, false), NOW);
		assertThat(monitor.getCertificate()).isNotNull();
		monitor.update(settings("https://example.org", 60, false), NOW);
		assertThat(monitor.getCertificate()).isNull();
		assertThat(monitor.isCertificateExpiring()).isFalse();
	}

	private static CheckOutcome answer(Instant time, TlsCertificate certificate) {
		return new CheckOutcome(time, null, true, certificate);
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

	private static MonitorSettings texts(String expectedText, String forbiddenText) {
		return new MonitorSettings("Example", "https://example.com", CheckMethod.GET, 3_600, 10_000, 200,
				expectedText, forbiddenText, true);
	}

	private static MonitorSettings settings(String url, int intervalSec, boolean enabled) {
		return new MonitorSettings("Example", url, CheckMethod.GET, intervalSec, 10_000, 200, null, null, enabled);
	}

}
