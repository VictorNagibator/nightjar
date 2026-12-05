package dev.nightjar.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.ModelAndView;

/**
 * Shows errors of pages as an error page, and errors of fragments as a message in
 * their place. Takes precedence over {@link ApiExceptionHandler}.
 */
@ControllerAdvice(annotations = PageController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class PageExceptionHandler {

	@ExceptionHandler(ErrorResponseException.class)
	ModelAndView handle(ErrorResponseException ex, HttpServletRequest request, HttpServletResponse response) {
		// Such as Retry-After.
		ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
		var view = new ModelAndView(Htmx.isRequest(request) ? "error :: message" : "error");
		view.setStatus(ex.getStatusCode());
		view.addObject("status", ex.getStatusCode().value());
		return view;
	}

}
