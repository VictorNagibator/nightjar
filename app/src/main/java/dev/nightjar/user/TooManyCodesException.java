package dev.nightjar.user;

import java.time.Instant;

import org.springframework.security.core.AuthenticationException;

/** The password was right, but too many codes were wrong for this one to be checked. */
class TooManyCodesException extends AuthenticationException {

	private final Instant blockedUntil;

	TooManyCodesException(Instant blockedUntil) {
		super("Too many wrong codes");
		this.blockedUntil = blockedUntil;
	}

	Instant blockedUntil() {
		return blockedUntil;
	}

}
