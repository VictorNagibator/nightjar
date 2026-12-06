package dev.nightjar.stats;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Days in a time zone, built from hourly statistics. An hour belongs to the day in which
 * it starts. In zones whose offset is whole hours, the days are exact; where it is not,
 * such as India's +05:30, a day's first and last hours straddle midnight and may be
 * counted on either side of it. Days of 23 or 25 hours, when clocks change, are kept as
 * they are.
 */
final class LocalDays {

	private LocalDays() {
	}

	/**
	 * Where the last {@code days} days begin and end, today included.
	 * @return {@code days + 1} instants: the start of each day, then the end of today
	 */
	static List<Instant> bounds(Instant now, ZoneId zone, int days) {
		LocalDate today = LocalDate.ofInstant(now, zone);
		List<Instant> bounds = new ArrayList<>(days + 1);
		for (int i = days - 1; i >= -1; i--) {
			bounds.add(today.minusDays(i).atStartOfDay(zone).toInstant());
		}
		return bounds;
	}

	/**
	 * Splits hours, oldest first, among the days that {@link #bounds} describes. Hours
	 * outside them are left out.
	 */
	static List<List<HourlyStat>> group(List<HourlyStat> hours, List<Instant> bounds) {
		List<List<HourlyStat>> days = new ArrayList<>(bounds.size() - 1);
		int next = 0;
		for (int i = 0; i < bounds.size() - 1; i++) {
			List<HourlyStat> day = new ArrayList<>();
			while (next < hours.size() && hours.get(next).hour().isBefore(bounds.get(i + 1))) {
				if (!hours.get(next).hour().isBefore(bounds.get(i))) {
					day.add(hours.get(next));
				}
				next++;
			}
			days.add(day);
		}
		return days;
	}

}
