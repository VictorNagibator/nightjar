package dev.nightjar.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Requests made by htmx, and the response headers that it acts on. */
public final class Htmx {

	private Htmx() {
	}

	public static boolean isRequest(HttpServletRequest request) {
		return "true".equals(request.getHeader("HX-Request"));
	}

	/** Makes htmx load the page in full, whatever the status of the response. */
	public static void redirect(HttpServletResponse response, String url) {
		response.setHeader("HX-Redirect", url);
	}

}
