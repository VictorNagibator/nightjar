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
		sendHtml(response, ex, alert(ex));
	}

	/**
	 * The password was right, but the account has a second factor. The login form gets a
	 * field for the code, which it posts along with the email and password it still holds.
	 */
	void askForCode(HttpServletRequest request, HttpServletResponse response, String detail) {
		var ex = new ResponseStatusException(HttpStatus.UNAUTHORIZED, detail);
		if (!Htmx.isRequest(request)) {
			ex.getBody().setProperty("codeRequired", true);
			resolver.resolveException(request, response, null, ex);
			return;
		}
		sendHtml(response, ex, alert(ex) + """
				<label>Code
					<input name="code" autocomplete="one-time-code" autocapitalize="none" spellcheck="false" required autofocus>
				</label>
				""");
	}

	private static String alert(ErrorResponseException ex) {
		return "<p class=\"alert\" role=\"alert\">" + HtmlUtils.htmlEscape(ex.getBody().getDetail()) + "</p>";
	}

	private static void sendHtml(HttpServletResponse response, ErrorResponseException ex, String html) {
		response.setStatus(ex.getStatusCode().value());
		ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
		response.setContentType(MediaType.TEXT_HTML_VALUE);
		response.setCharacterEncoding("UTF-8");
		try {
			response.getWriter().write(html);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
