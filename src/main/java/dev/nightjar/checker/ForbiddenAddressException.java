package dev.nightjar.checker;

import java.io.IOException;
import java.net.InetAddress;

/** A check tried to connect to an address that {@link AddressPolicy} refuses. */
class ForbiddenAddressException extends IOException {

	ForbiddenAddressException(InetAddress address) {
		super("Connections to " + address.getHostAddress() + " are not allowed");
	}

}
