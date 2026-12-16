package dev.nightjar.engine;

import java.security.cert.Certificate;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

/**
 * The certificates that the servers of one check presented, of which only the one that
 * expires first is kept. Written by the thread that connects, once each handshake has
 * been verified.
 */
final class ServerCertificates {

	/** Those of the check that the current thread runs, if any. */
	static final ScopedValue<ServerCertificates> CURRENT = ScopedValue.newInstance();

	private CertificateExpiry first;

	/** Records the server's own certificate, the first of the chain it presented. */
	synchronized void record(String host, SSLSession session) throws SSLPeerUnverifiedException {
		Certificate[] chain = session.getPeerCertificates();
		if (chain.length == 0 || !(chain[0] instanceof X509Certificate certificate)) {
			return;
		}
		CertificateExpiry expiry = new CertificateExpiry(host, certificate.getNotAfter().toInstant());
		if (first == null || expiry.expiresAt().isBefore(first.expiresAt())) {
			first = expiry;
		}
	}

	/** Null if no connection of the check used TLS. */
	synchronized CertificateExpiry first() {
		return first;
	}

}
