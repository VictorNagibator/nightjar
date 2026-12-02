package dev.nightjar.checker;

enum CheckError {

	/** No response headers within the monitor's timeout. */
	TIMEOUT,

	DNS,

	CONNECT,

	TLS,

	UNEXPECTED_STATUS,

	/** Anything else, such as a dropped connection or a redirect loop. */
	OTHER

}
