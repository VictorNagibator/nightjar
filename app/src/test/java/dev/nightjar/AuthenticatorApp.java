package dev.nightjar;

import java.nio.ByteBuffer;
import java.time.Instant;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Makes codes from the key as the page shows it, independently of the application's code. */
final class AuthenticatorApp {

	private AuthenticatorApp() {
	}

	static String code(String key) {
		var secret = ByteBuffer.allocate(20);
		long buffer = 0;
		int bits = 0;
		for (char c : key.replace(" ", "").toCharArray()) {
			buffer = (buffer << 5) | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);
			bits += 5;
			if (bits >= 8) {
				bits -= 8;
				secret.put((byte) (buffer >> bits));
				buffer &= (1L << bits) - 1;
			}
		}
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(secret.array(), "HmacSHA1"));
			byte[] hash = mac.doFinal(
					ByteBuffer.allocate(8).putLong(Instant.now().getEpochSecond() / 30).array());
			int number = ByteBuffer.wrap(hash).getInt(hash[19] & 0xf) & 0x7fffffff;
			return "%06d".formatted(number % 1_000_000);
		}
		catch (java.security.GeneralSecurityException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
