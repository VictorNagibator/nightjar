package dev.nightjar.checker;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.UnknownHostException;

/**
 * A socket that connects only to addresses its policy permits. The check happens on the
 * address actually being connected to, after any DNS lookup, so it covers IP literals,
 * every redirect and DNS rebinding alike.
 */
final class GuardedSocket extends Socket {

	private final AddressPolicy policy;

	GuardedSocket(AddressPolicy policy) {
		this.policy = policy;
	}

	/** {@link Socket#connect(SocketAddress)} delegates here as well. */
	@Override
	public void connect(SocketAddress endpoint, int timeout) throws IOException {
		if (!(endpoint instanceof InetSocketAddress target)) {
			throw new IOException("Unsupported address type: " + endpoint);
		}
		if (target.isUnresolved()) {
			// Socket would resolve it itself, out of the policy's sight.
			throw new UnknownHostException(target.getHostString() + ": not resolved");
		}
		if (!policy.permits(target.getAddress())) {
			throw new ForbiddenAddressException(target.getAddress());
		}
		super.connect(endpoint, timeout);
	}

}
