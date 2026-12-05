package dev.nightjar.web;

/** The policy of every page. */
public final class ContentSecurityPolicy {

	/** No inline scripts or styles anywhere, so that injected markup cannot run. */
	public static final String DIRECTIVES = "default-src 'self'; script-src 'self'; style-src 'self'; "
			+ "img-src 'self' data:; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";

	private ContentSecurityPolicy() {
	}

}
