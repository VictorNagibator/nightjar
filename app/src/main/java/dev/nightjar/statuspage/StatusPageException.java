package dev.nightjar.statuspage;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** A change to status pages that cannot be made; the detail is meant for the user. */
class StatusPageException extends ErrorResponseException {

	/** The form field that the detail is about, or null if it concerns the whole form. */
	private final String field;

	private StatusPageException(String field, String detail) {
		super(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail), null);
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
