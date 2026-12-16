package dev.nightjar.monitor;

import java.time.Instant;

/**
 * @param failure readable reason of the failure, null if the check succeeded
 * @param answered whether the site sent a response, even an unexpected one
 * @param certificate of the server that answered over TLS, null without a response or
 * without TLS
 */
public record CheckOutcome(Instant checkedAt, String failure, boolean answered, TlsCertificate certificate) {

	/** An outcome without TLS: an answer if it succeeded, none otherwise. */
	public CheckOutcome(Instant checkedAt, String failure) {
		this(checkedAt, failure, failure == null, null);
	}

	boolean success() {
		return failure == null;
	}

}
