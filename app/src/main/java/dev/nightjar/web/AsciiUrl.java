package dev.nightjar.web;

import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * URLs as people type them and as requests need them. A browser shows
 * {@code https://пример.рф/цены} but asks for {@code https://xn--e1afmkfd.xn--p1ai/%D1%86...}:
 * a request line and a DNS query take ASCII only.
 */
public final class AsciiUrl {

	/**
	 * Scheme, host, which may be an IPv6 address in brackets, and the rest from the port on.
	 * A host with credentials does not match.
	 */
	private static final Pattern URL = Pattern.compile(
			"(?<scheme>https?://)(?<host>\\[[^/?#@\\[\\]]+\\]|[^/?#:@\\[\\]]+)(?<rest>(:\\d*)?([/?#].*)?)",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	/**
	 * Characters that browsers keep (IDNA 2008) but {@link IDN} replaces or drops (IDNA 2003),
	 * which gives the name of another site: sharp s, final sigma and the zero-width joiners.
	 */
	private static final Pattern AMBIGUOUS = Pattern.compile("[\\u00DF\\u03C2\\u200C\\u200D]");

	private AsciiUrl() {
	}

	/**
	 * Encodes the characters outside ASCII and leaves the rest as it is, so an address that
	 * has none comes back unchanged.
	 * @throws IllegalArgumentException if the host cannot be a domain name, or is one that
	 * has to be given as Punycode because it would be taken for another
	 */
	public static String of(String url) {
		if (isAscii(url)) {
			return url;
		}
		Matcher parts = URL.matcher(url);
		if (!parts.matches()) {
			throw new IllegalArgumentException("Not an http or https URL");
		}
		return parts.group("scheme") + asciiHost(parts.group("host")) + percentEncode(parts.group("rest"));
	}

	private static String asciiHost(String host) {
		if (isAscii(host)) {
			return host;
		}
		if (AMBIGUOUS.matcher(host).find()) {
			throw new IllegalArgumentException("The host has to be given as Punycode");
		}
		return IDN.toASCII(host);
	}

	private static String percentEncode(String text) {
		StringBuilder encoded = new StringBuilder();
		for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
			if (b >= 0) {
				encoded.append((char) b);
			}
			else {
				encoded.append('%').append("%02X".formatted(b));
			}
		}
		return encoded.toString();
	}

	private static boolean isAscii(String text) {
		return text.chars().allMatch((c) -> c < 128);
	}

}
