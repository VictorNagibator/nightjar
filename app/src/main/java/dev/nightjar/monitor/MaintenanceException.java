package dev.nightjar.monitor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** A maintenance window that cannot be planned or ended; the detail is meant for the user. */
class MaintenanceException extends ErrorResponseException {

	private MaintenanceException(HttpStatus status, String detail) {
		super(status, ProblemDetail.forStatusAndDetail(status, detail), null);
	}

	static MaintenanceException invalid(String detail) {
		return new MaintenanceException(HttpStatus.BAD_REQUEST, detail);
	}

	static MaintenanceException limitReached(int limit) {
		return new MaintenanceException(HttpStatus.CONFLICT,
				"You already have %d planned maintenance windows, the most allowed".formatted(limit));
	}

	static MaintenanceException over() {
		return new MaintenanceException(HttpStatus.CONFLICT, "This maintenance is already over");
	}

}
