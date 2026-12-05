package dev.nightjar.notification;

import java.time.Duration;

/** Never carries a cause: messages of HTTP exceptions contain the URL, and it the token. */
class TelegramException extends RuntimeException {

	/** No answer from Telegram, or not a valid one. */
	static final int NO_ANSWER = 0;

	private final int code;

	private final Duration retryAfter;

	TelegramException(int code, String description, Duration retryAfter) {
		super("Telegram: " + code + " " + description);
		this.code = code;
		this.retryAfter = retryAfter;
	}

	int code() {
		return code;
	}

	/** How long Telegram asks to wait, or null. */
	Duration retryAfter() {
		return retryAfter;
	}

}
