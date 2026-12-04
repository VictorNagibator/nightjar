package dev.nightjar.monitor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

class MonitorLimitExceededException extends ErrorResponseException {

	MonitorLimitExceededException(int limit) {
		super(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
				"You already have the maximum of %d monitors; delete one to add another".formatted(limit)), null);
	}

}
