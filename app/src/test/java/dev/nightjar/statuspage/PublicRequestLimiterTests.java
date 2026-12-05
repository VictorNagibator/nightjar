package dev.nightjar.statuspage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PublicRequestLimiterTests {

	private static final Instant MINUTE = Instant.parse("2026-12-05T12:00:00Z");

	private final MutableClock clock = new MutableClock();

	private final PublicRequestLimiter limiter = new PublicRequestLimiter(
			new StatusPageProperties(10, Duration.ofSeconds(60), 3), clock);

	@Test
	void limitsEachClientPerMinute() {
		clock.now = MINUTE.plusSeconds(15);
		for (int i = 0; i < 3; i++) {
			assertThat(limiter.acquire("203.0.113.7")).isZero();
		}
		assertThat(limiter.acquire("203.0.113.7")).isEqualTo(45);
		assertThat(limiter.acquire("203.0.113.8")).isZero();
	}

	@Test
	void startsOverEachMinute() {
		clock.now = MINUTE.minusMillis(1);
		for (int i = 0; i < 3; i++) {
			limiter.acquire("client");
		}
		assertThat(limiter.acquire("client")).isEqualTo(1);

		clock.now = MINUTE;
		assertThat(limiter.acquire("client")).isZero();
	}

	private static final class MutableClock extends Clock {

		Instant now = MINUTE;

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

	}

}
