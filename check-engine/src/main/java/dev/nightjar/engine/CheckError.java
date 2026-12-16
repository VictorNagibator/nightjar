package dev.nightjar.engine;

/** Why a check failed. */
public enum CheckError {

	/** No response headers within the monitor's timeout. */
	TIMEOUT,

	DNS,

	CONNECT,

	TLS,

	UNEXPECTED_STATUS,

	/** The body lacks the text that the monitor expects, at least in its first megabyte. */
	TEXT_MISSING,

	/** The body contains the text that the monitor forbids. */
	TEXT_FOUND,

	/** The host resolved to an address that checks may not reach, such as a private one. */
	FORBIDDEN_ADDRESS,

	/** Anything else, such as a dropped connection or a redirect loop. */
	OTHER

}
