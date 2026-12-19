package dev.nightjar.user;

import org.springframework.security.core.AuthenticationException;

/** The password was right, but the code of the second factor is missing or wrong. */
class TwoFactorException extends AuthenticationException {

	private final boolean missing;

	private TwoFactorException(String message, boolean missing) {
		super(message);
		this.missing = missing;
	}

	static TwoFactorException missing() {
		return new TwoFactorException("Enter the code from your authenticator app, or a recovery code", true);
	}

	static TwoFactorException wrong() {
		return new TwoFactorException("This code is wrong or was used already. Wait for the next one", false);
	}

	boolean isMissing() {
		return missing;
	}

}
