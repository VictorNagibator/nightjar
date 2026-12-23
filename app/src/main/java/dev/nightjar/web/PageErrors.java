package dev.nightjar.web;

import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.validation.BindingResult;
import org.springframework.web.ErrorResponseException;

/** Errors that a page shows next to the form that caused them. */
public final class PageErrors {

	private PageErrors() {
	}

	/** The first message for each invalid field of the form. */
	public static Map<String, String> byField(BindingResult binding) {
		Map<String, String> errors = new LinkedHashMap<>();
		binding.getFieldErrors().forEach((error) -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
		return errors;
	}

	/** Gives the response the status and headers of the error, such as {@code Retry-After}. */
	public static void apply(ErrorResponseException ex, HttpServletResponse response) {
		response.setStatus(ex.getStatusCode().value());
		ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
	}

}
