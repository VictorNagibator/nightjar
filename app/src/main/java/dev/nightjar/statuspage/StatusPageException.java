package dev.nightjar.statuspage;

/** A change to status pages that cannot be made; the message is meant for the user. */
class StatusPageException extends RuntimeException {

	/** The form field that the message is about, or null if it concerns the whole form. */
	private final String field;

	private StatusPageException(String field, String message) {
		super(message);
		this.field = field;
	}

	static StatusPageException limitReached(int limit) {
		return new StatusPageException(null, "You already have %d status pages, the most allowed".formatted(limit));
	}

	static StatusPageException slugTaken() {
		return new StatusPageException("slug", "this address is taken");
	}

	String field() {
		return field;
	}

}
