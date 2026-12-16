package dev.nightjar.engine;

import java.time.Instant;

/**
 * @param latencyMs time until the response headers arrived, null without a response
 * @param errorType null if the check succeeded
 * @param certificate of the HTTPS server that answered, or of the one that expires first
 * if redirects led through several; null without a response or without TLS, and in
 * reports of checkers older than this field
 */
public record CheckResult(Instant checkedAt, boolean success, Integer httpStatus, Integer latencyMs,
		CheckError errorType, CertificateExpiry certificate) {

	public static CheckResult response(Instant checkedAt, int httpStatus, int latencyMs, boolean expected) {
		return response(checkedAt, httpStatus, latencyMs, expected, null);
	}

	public static CheckResult response(Instant checkedAt, int httpStatus, int latencyMs, boolean expected,
			CertificateExpiry certificate) {
		return new CheckResult(checkedAt, expected, httpStatus, latencyMs,
				expected ? null : CheckError.UNEXPECTED_STATUS, certificate);
	}

	/** A response with the expected status whose body did not pass. */
	static CheckResult unexpectedBody(Instant checkedAt, int httpStatus, int latencyMs, CheckError error,
			CertificateExpiry certificate) {
		return new CheckResult(checkedAt, false, httpStatus, latencyMs, error, certificate);
	}

	public static CheckResult failure(Instant checkedAt, CheckError error) {
		return new CheckResult(checkedAt, false, null, null, error, null);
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
			case TEXT_MISSING -> "The expected text is missing from the response";
			case TEXT_FOUND -> "The response contains the forbidden text";
			case FORBIDDEN_ADDRESS -> "The host resolves to a private or reserved address";
			case OTHER -> "Request failed";
		};
	}

}
