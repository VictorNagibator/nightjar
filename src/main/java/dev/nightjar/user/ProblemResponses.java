package dev.nightjar.user;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Renders errors raised in security filters as problem details, through the same
 * handler as errors raised by controllers.
 */
final class ProblemResponses {

	private final HandlerExceptionResolver resolver;

	ProblemResponses(HandlerExceptionResolver resolver) {
		this.resolver = resolver;
	}

	void send(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String detail) {
		send(request, response, new ResponseStatusException(status, detail));
	}

	void send(HttpServletRequest request, HttpServletResponse response, ErrorResponseException ex) {
		resolver.resolveException(request, response, null, ex);
	}

}
