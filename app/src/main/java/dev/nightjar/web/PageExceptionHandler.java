package dev.nightjar.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.TypeMismatchException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.ModelAndView;

/**
 * Shows errors of pages as an error page, and errors of fragments as a message in
 * their place: those the code raises, and those of a malformed request, such as an
 * address that is not a number. Takes precedence over {@link ApiExceptionHandler}.
 */
@ControllerAdvice(annotations = PageController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class PageExceptionHandler {

	@ExceptionHandler({ ErrorResponseException.class, ServletRequestBindingException.class,
			MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
			MissingServletRequestPartException.class, TypeMismatchException.class,
			HttpMessageNotReadableException.class })
	ModelAndView handle(Exception ex, HttpServletRequest request, HttpServletResponse response) {
		HttpStatusCode status = HttpStatus.BAD_REQUEST;
		if (ex instanceof ErrorResponse error) {
			status = error.getStatusCode();
			// Such as Retry-After.
			HttpHeaders headers = error.getHeaders();
			headers.forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
		}
		var view = new ModelAndView(Htmx.isRequest(request) ? "error :: message" : "error");
		view.setStatus(status);
		view.addObject("status", status.value());
		return view;
	}

}
