package dev.nightjar.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The second factor of users who turned it on: a code from their authenticator app, or
 * one of the recovery codes they kept. No code is accepted twice.
 */
@Component
class TwoFactor {

	static final int RECOVERY_CODES = 10;

	/** Steps before and after the current one whose codes are taken, for clocks that are off. */
	private static final int TOLERANCE = 1;

	/** How long a setup may take; after that the key is as good as lost. */
	static final Duration SETUP_LIFETIME = Duration.ofMinutes(15);

	private static final SecureRandom RANDOM = new SecureRandom();

	private final JdbcClient jdbc;

	private final Clock clock;

	private final UserAccounts accounts;

	TwoFactor(JdbcClient jdbc, Clock clock, UserAccounts accounts) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.accounts = accounts;
	}

	boolean enabled(long userId) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM two_factor WHERE user_id = ? AND enabled_at IS NOT NULL)")
			.param(userId)
			.query(Boolean.class)
			.single();
	}

	int recoveryCodesLeft(long userId) {
		return jdbc.sql("SELECT count(*) FROM recovery_codes WHERE user_id = ?")
			.param(userId)
			.query(Integer.class)
			.single();
	}

	/**
	 * Makes a new secret, which changes nothing at sign-in until {@link #confirm}. One from
	 * a setup that was not finished is replaced.
	 * @return the secret, or empty if the second factor is on already
	 */
	Optional<byte[]> begin(long userId) {
		byte[] secret = new byte[Totp.SECRET_BYTES];
		RANDOM.nextBytes(secret);
		return jdbc.sql("""
				INSERT INTO two_factor (user_id, secret, started_at) VALUES (?, ?, ?)
				ON CONFLICT (user_id) DO UPDATE
				SET secret = EXCLUDED.secret, started_at = EXCLUDED.started_at, last_step = 0
				WHERE two_factor.enabled_at IS NULL
				RETURNING secret
				""").params(userId, secret, utc(clock.instant())).query(byte[].class).optional();
	}

	/** Whether a setup waits for {@link #confirm} and has not expired. */
	boolean pending(long userId) {
		return jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM two_factor WHERE user_id = ? AND enabled_at IS NULL AND started_at > ?)
				""")
			.params(userId, utc(clock.instant().minus(SETUP_LIFETIME)))
			.query(Boolean.class)
			.single();
	}

	/**
	 * Turns the second factor on if the code shows that the app has the secret, and ends the
	 * user's other sessions: whoever stole the password may be signed in without a code.
	 * @param sessionId the session that stays
	 * @return the recovery codes, the only time they are seen, or empty if the code is wrong
	 * or the setup expired
	 */
	@Transactional
	Optional<List<String>> confirm(long userId, String code, String sessionId) {
		if (!pending(userId) || !acceptAppCode(userId, normalize(code))) {
			return Optional.empty();
		}
		int enabled = jdbc.sql("UPDATE two_factor SET enabled_at = ? WHERE user_id = ? AND enabled_at IS NULL")
			.params(utc(clock.instant()), userId)
			.update();
		if (enabled == 0) {
			return Optional.empty();
		}
		accounts.endOtherSessions(userId, sessionId);
		return Optional.of(makeRecoveryCodes(userId));
	}

	/**
	 * Replaces the recovery codes, used or not.
	 * @return the new ones, the only time they are seen, or empty if the second factor is off
	 */
	@Transactional
	Optional<List<String>> renewRecoveryCodes(long userId) {
		// Locked: two requests at once would otherwise leave the user with twice the codes.
		boolean on = jdbc.sql("SELECT user_id FROM two_factor WHERE user_id = ? AND enabled_at IS NOT NULL FOR UPDATE")
			.param(userId)
			.query(Long.class)
			.optional()
			.isPresent();
		if (!on) {
			return Optional.empty();
		}
		jdbc.sql("DELETE FROM recovery_codes WHERE user_id = ?").param(userId).update();
		return Optional.of(makeRecoveryCodes(userId));
	}

	private List<String> makeRecoveryCodes(long userId) {
		List<String> codes = new ArrayList<>();
		for (int i = 0; i < RECOVERY_CODES; i++) {
			byte[] random = new byte[10];
			RANDOM.nextBytes(random);
			// 80 random bits, 16 characters.
			String recovery = Totp.base32(random).toLowerCase(Locale.ROOT);
			jdbc.sql("INSERT INTO recovery_codes (user_id, code_hash) VALUES (?, ?)")
				.params(userId, Secrets.hash(recovery))
				.update();
			codes.add(String.join("-", recovery.substring(0, 4), recovery.substring(4, 8), recovery.substring(8, 12),
					recovery.substring(12)));
		}
		return codes;
	}

	/** Whether the code is right, and uses it up. */
	@Transactional
	boolean accept(long userId, String code) {
		String normalized = normalize(code);
		return acceptAppCode(userId, normalized)
				|| jdbc.sql("DELETE FROM recovery_codes WHERE user_id = ? AND code_hash = ?")
					.params(userId, Secrets.hash(normalized))
					.update() > 0;
	}

	/** Also drops the recovery codes. */
	void disable(long userId) {
		jdbc.sql("DELETE FROM two_factor WHERE user_id = ?").param(userId).update();
	}

	private boolean acceptAppCode(long userId, String code) {
		Optional<byte[]> secret = jdbc.sql("SELECT secret FROM two_factor WHERE user_id = ?")
			.param(userId)
			.query(byte[].class)
			.optional();
		if (secret.isEmpty()) {
			return false;
		}
		Instant now = clock.instant();
		for (long step = Totp.step(now) - TOLERANCE; step <= Totp.step(now) + TOLERANCE; step++) {
			if (equal(Totp.code(secret.get(), step), code)) {
				// Of two requests with the same code, only one finds an earlier step.
				return jdbc.sql("UPDATE two_factor SET last_step = ? WHERE user_id = ? AND last_step < ?")
					.params(step, userId, step)
					.update() > 0;
			}
		}
		return false;
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	/** People type the spaces and hyphens that codes are shown with, or leave them out. */
	private static String normalize(String code) {
		return code.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT);
	}

	private static boolean equal(String expected, String actual) {
		return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
	}

}
