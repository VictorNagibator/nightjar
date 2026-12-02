package dev.nightjar.monitor;

import java.time.Instant;

/** @param failure readable reason of the failure, null if the check succeeded */
public record CheckOutcome(Instant checkedAt, String failure) {

	boolean success() {
		return failure == null;
	}

}
