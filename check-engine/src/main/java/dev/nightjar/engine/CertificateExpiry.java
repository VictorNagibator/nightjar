package dev.nightjar.engine;

import java.time.Instant;

/**
 * When the TLS certificate that a check depended on stops being valid. A check that
 * followed redirects across several HTTPS hosts reports the certificate that expires
 * first: the check fails as soon as any of them does.
 * @param host the host name the certificate was presented for
 */
public record CertificateExpiry(String host, Instant expiresAt) {
}
