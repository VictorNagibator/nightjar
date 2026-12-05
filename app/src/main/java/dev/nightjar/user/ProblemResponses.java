package dev.nightjar.user;

import java.io.IOException;
import java.io.UncheckedIOException;

import dev.nightjar.web.Htmx;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.util.HtmlUtils;

/**
 * Renders errors raised in security filters as problem details, through the same
 * handler as errors raised by controllers. Pages get a message to show in the form
 * instead.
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
		if (!Htmx.isRequest(request)) {
			resolver.resolveException(request, response, null, ex);
			return;
		}
		response.setStatus(ex.getStatusCode().value());
		ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
		response.setContentType(MediaType.TEXT_HTML_VALUE);
		response.setCharacterEncoding("UTF-8");
		try {
			response.getWriter()
				.write("<p class=\"alert\" role=\"alert\">" + HtmlUtils.htmlEscape(ex.getBody().getDetail()) + "</p>");
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
