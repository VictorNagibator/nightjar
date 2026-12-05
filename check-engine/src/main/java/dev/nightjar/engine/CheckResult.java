package dev.nightjar.engine;

import java.time.Instant;

/**
 * @param latencyMs time until the response headers arrived, null without a response
 * @param errorType null if the check succeeded
 */
public record CheckResult(Instant checkedAt, boolean success, Integer httpStatus, Integer latencyMs, CheckError errorType) {

	public static CheckResult response(Instant checkedAt, int httpStatus, int latencyMs, boolean expected) {
		return new CheckResult(checkedAt, expected, httpStatus, latencyMs,
				expected ? null : CheckError.UNEXPECTED_STATUS);
	}

	public static CheckResult failure(Instant checkedAt, CheckError error) {
		return new CheckResult(checkedAt, false, null, null, error);
	}

	/** Returns null if the check succeeded. */
	public String describeFailure() {
		return switch (errorType) {
			case null -> null;
			case TIMEOUT -> "No response in time";
			case DNS -> "Host name could not be resolved";
			case CONNECT -> "Connection failed";
			case TLS -> "TLS error";
			case UNEXPECTED_STATUS -> "Unexpected HTTP status " + httpStatus;
			case FORBIDDEN_ADDRESS -> "The host resolves to a private or reserved address";
			case OTHER -> "Request failed";
		};
	}

}
