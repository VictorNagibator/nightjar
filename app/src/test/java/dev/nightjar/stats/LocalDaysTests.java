package dev.nightjar.stats;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LocalDaysTests {

	@Test
	void startsDaysAtLocalMidnight() {
		Instant now = Instant.parse("2026-12-06T10:00:00Z");

		assertThat(LocalDays.bounds(now, ZoneId.of("Asia/Novosibirsk"), 2)).containsExactly(
				Instant.parse("2026-12-04T17:00:00Z"), Instant.parse("2026-12-05T17:00:00Z"),
				Instant.parse("2026-12-06T17:00:00Z"));
	}

	@Test
	void todayDependsOnTheZone() {
		// Still the 5th in New York, already the 6th in UTC.
		Instant now = Instant.parse("2026-12-06T02:00:00Z");

		assertThat(LocalDays.bounds(now, ZoneId.of("America/New_York"), 1))
			.containsExactly(Instant.parse("2026-12-05T05:00:00Z"), Instant.parse("2026-12-06T05:00:00Z"));
		assertThat(LocalDays.bounds(now, ZoneId.of("UTC"), 1))
			.containsExactly(Instant.parse("2026-12-06T00:00:00Z"), Instant.parse("2026-12-07T00:00:00Z"));
	}

	@Test
	void keepsTheLengthOfDaysWhenClocksChange() {
		// Berlin moves its clocks forward on 29 March 2026: that day has 23 hours.
		List<Instant> bounds = LocalDays.bounds(Instant.parse("2026-03-30T12:00:00Z"), ZoneId.of("Europe/Berlin"), 2);

		assertThat(bounds).containsExactly(Instant.parse("2026-03-28T23:00:00Z"),
				Instant.parse("2026-03-29T22:00:00Z"), Instant.parse("2026-03-30T22:00:00Z"));
	}

	@Test
	void putsEachHourInTheDayItStartsIn() {
		// India is at +05:30: the hour from 18:00 UTC starts at 23:30, before midnight.
		List<Instant> bounds = LocalDays.bounds(Instant.parse("2026-12-06T12:00:00Z"), ZoneId.of("Asia/Kolkata"), 2);
		HourlyStat beforeFirst = hour("2026-12-04T18:00:00Z");
		HourlyStat lastOfFirst = hour("2026-12-05T18:00:00Z");
		HourlyStat firstOfToday = hour("2026-12-05T19:00:00Z");

		List<List<HourlyStat>> days = LocalDays.group(List.of(beforeFirst, lastOfFirst, firstOfToday), bounds);

		assertThat(days).containsExactly(List.of(lastOfFirst), List.of(firstOfToday));
	}

	private static HourlyStat hour(String start) {
		return new HourlyStat(Instant.parse(start), 3_600_000, 0, 60, 0, 100, 150);
	}

}
