package dev.nightjar;

import jakarta.servlet.http.Cookie;

import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Sends the CSRF token as a browser does: the cookie and the same value in the header.
 * Unlike Spring Security's {@code csrf()}, this leaves the application's token
 * repository in place, which the shared test context would otherwise keep replaced.
 */
public final class Xsrf {

	private static final String TOKEN = "test-token";

	private Xsrf() {
	}

	public static RequestPostProcessor xsrf() {
		return (request) -> {
			request.setCookies(new Cookie("XSRF-TOKEN", TOKEN));
			request.addHeader("X-XSRF-TOKEN", TOKEN);
			return request;
		};
	}

}
