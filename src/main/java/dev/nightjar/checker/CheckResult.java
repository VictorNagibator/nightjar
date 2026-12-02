package dev.nightjar.checker;

import java.time.Instant;

/**
 * @param latencyMs time until the response headers arrived, null without a response
 * @param errorType null if the check succeeded
 */
record CheckResult(Instant checkedAt, boolean success, Integer httpStatus, Integer latencyMs, CheckError errorType) {

	static CheckResult response(Instant checkedAt, int httpStatus, int latencyMs, boolean expected) {
		return new CheckResult(checkedAt, expected, httpStatus, latencyMs,
				expected ? null : CheckError.UNEXPECTED_STATUS);
	}

	static CheckResult failure(Instant checkedAt, CheckError error) {
		return new CheckResult(checkedAt, false, null, null, error);
	}

}
