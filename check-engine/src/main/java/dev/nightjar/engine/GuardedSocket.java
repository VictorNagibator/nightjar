package dev.nightjar.engine;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.UnknownHostException;

/**
 * A socket that connects only to addresses its policy permits, and only while the
 * address has a free slot in the limiter. The check happens on the address actually
 * being connected to, after any DNS lookup, so it covers IP literals, every redirect and
 * DNS rebinding alike.
 */
final class GuardedSocket extends Socket {

	private final AddressPolicy policy;

	private final ConnectionLimiter limiter;

	/** Guarded by this: the address whose slot this socket holds, if any. */
	private InetAddress slot;

	GuardedSocket(AddressPolicy policy, ConnectionLimiter limiter) {
		this.policy = policy;
		this.limiter = limiter;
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
		InetAddress address = target.getAddress();
		if (!policy.permits(address)) {
			throw new ForbiddenAddressException(address);
		}
		acquireSlot(address);
		try {
			super.connect(endpoint, timeout);
		}
		catch (IOException | RuntimeException ex) {
			releaseSlot();
			throw ex;
		}
	}

	@Override
	public void close() throws IOException {
		try {
			super.close();
		}
		finally {
			releaseSlot();
		}
	}

	private void acquireSlot(InetAddress address) throws InterruptedIOException {
		synchronized (this) {
			if (slot != null) {
				throw new IllegalStateException("Already connected");
			}
		}
		ConnectionWait wait = ConnectionWait.CURRENT.isBound() ? ConnectionWait.CURRENT.get() : null;
		if (wait != null) {
			wait.begin();
		}
		try {
			limiter.acquire(address);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException("Interrupted while waiting for a connection slot");
		}
		finally {
			if (wait != null) {
				wait.end();
			}
		}
		synchronized (this) {
			slot = address;
		}
	}

	/** Idempotent: close may be called more than once, also after a failed connect. */
	private void releaseSlot() {
		InetAddress released;
		synchronized (this) {
			released = slot;
			slot = null;
		}
		if (released != null) {
			limiter.release(released);
		}
	}

}
