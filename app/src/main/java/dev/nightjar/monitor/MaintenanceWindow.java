package dev.nightjar.monitor;

import java.time.Instant;
import java.util.List;

/**
 * Planned work during which some monitors are not checked.
 * @param endsAt exclusive; the monitors are checked again right then
 * @param monitors by name; those deleted since are left out
 */
record MaintenanceWindow(long id, String title, Instant startsAt, Instant endsAt, List<Target> monitors) {

	boolean startedBy(Instant now) {
		return !startsAt.isAfter(now);
	}

	boolean endedBy(Instant now) {
		return !endsAt.isAfter(now);
	}

	record Target(long id, String name) {
	}

}
