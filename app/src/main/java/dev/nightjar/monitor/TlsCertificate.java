package dev.nightjar.monitor;

import java.time.Instant;

/**
 * The TLS certificate a check depended on: the one that expires first, if redirects led
 * through several HTTPS hosts.
 * @param host the host name the certificate was presented for
 */
public record TlsCertificate(String host, Instant expiresAt) {
}
