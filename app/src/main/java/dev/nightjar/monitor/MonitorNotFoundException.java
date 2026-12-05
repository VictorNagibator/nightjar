package dev.nightjar.monitor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

class MonitorNotFoundException extends ErrorResponseException {

	MonitorNotFoundException(long id) {
		super(HttpStatus.NOT_FOUND,
				ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Monitor %d not found".formatted(id)), null);
	}

}
