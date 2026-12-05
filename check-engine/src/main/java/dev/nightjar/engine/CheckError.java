package dev.nightjar.engine;

/** Why a check failed. */
public enum CheckError {

	/** No response headers within the monitor's timeout. */
	TIMEOUT,

	DNS,

	CONNECT,

	TLS,

	UNEXPECTED_STATUS,

	/** The host resolved to an address that checks may not reach, such as a private one. */
	FORBIDDEN_ADDRESS,

	/** Anything else, such as a dropped connection or a redirect loop. */
	OTHER

}
