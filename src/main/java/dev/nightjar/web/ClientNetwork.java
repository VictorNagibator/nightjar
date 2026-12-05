package dev.nightjar.web;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.HexFormat;

import jakarta.servlet.http.HttpServletRequest;

/** Identifies a client for rate limits. */
public final class ClientNetwork {

	private ClientNetwork() {
	}

	/**
	 * The client's IPv4 address, or its IPv6 /64 network: one client usually has a whole
	 * one and could otherwise change address with every attempt.
	 */
	public static String of(HttpServletRequest request) {
		String remote = request.getRemoteAddr();
		InetAddress address;
		try {
			address = InetAddress.ofLiteral(remote);
		}
		catch (IllegalArgumentException ex) {
			return remote;
		}
		if (address instanceof Inet6Address) {
			return HexFormat.of().formatHex(Arrays.copyOf(address.getAddress(), 8)) + "/64";
		}
		return address.getHostAddress();
	}

}
