package dev.nightjar.user;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.web.util.UriComponentsBuilder;

/**
 * Time-based one-time passwords (RFC 6238) as every authenticator app makes them: six
 * digits, SHA-1, a new one every 30 seconds.
 */
final class Totp {

	static final int SECRET_BYTES = 20;

	private static final int STEP_SECONDS = 30;

	private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

	private Totp() {
	}

	static long step(Instant time) {
		return Math.floorDiv(time.getEpochSecond(), STEP_SECONDS);
	}

	static String code(byte[] secret, long step) {
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(secret, "HmacSHA1"));
			byte[] hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
			int offset = hash[hash.length - 1] & 0xf;
			int number = ByteBuffer.wrap(hash, offset, Integer.BYTES).getInt() & 0x7fffffff;
			return String.format(Locale.ROOT, "%06d", number % 1_000_000);
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("HMAC-SHA1 is always available", ex);
		}
	}

	/** What the QR code says: the key and how the app should label it. */
	static String uri(String email, byte[] secret) {
		return UriComponentsBuilder.fromUriString("otpauth://totp/Nightjar:{email}?secret={secret}&issuer=Nightjar")
			.encode()
			.buildAndExpand(email, base32(secret))
			.toUriString();
	}

	/** RFC 4648, without padding: how authenticator apps take a key typed by hand. */
	static String base32(byte[] bytes) {
		var text = new StringBuilder();
		int buffer = 0;
		int bits = 0;
		for (byte b : bytes) {
			buffer = (buffer << 8) | (b & 0xff);
			bits += 8;
			while (bits >= 5) {
				bits -= 5;
				text.append(BASE32.charAt((buffer >> bits) & 0x1f));
			}
			buffer &= (1 << bits) - 1;
		}
		if (bits > 0) {
			text.append(BASE32.charAt((buffer << (5 - bits)) & 0x1f));
		}
		return text.toString();
	}

}
