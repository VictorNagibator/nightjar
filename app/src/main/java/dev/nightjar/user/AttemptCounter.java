package dev.nightjar.user;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import dev.nightjar.common.Secrets;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.ErrorResponseException;

import static dev.nightjar.common.SqlTime.instant;
import static dev.nightjar.common.SqlTime.utc;

/**
 * Counts attempts per key in PostgreSQL, so that every instance enforces the same limits.
 * A key's window opens with its first attempt, and its count starts over once it closes.
 * Keys are stored as hashes: they hold emails and addresses.
 */
class AttemptCounter {

	private final JdbcClient jdbc;

	private final Clock clock;

	private final String table;

	private final String column;

	private final Duration window;

	/**
	 * @param table with the columns {@code key_hash} and {@code window_start}
	 * @param column the table's column with the count
	 */
	AttemptCounter(JdbcClient jdbc, Clock clock, String table, String column, Duration window) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.table = table;
		this.column = column;
		this.window = window;
	}

	/**
	 * Counts the attempt and checks it against the limit in one statement, so that
	 * concurrent attempts cannot slip past it together.
	 * @return when attempts become possible again, or empty if this one may proceed
	 */
	Optional<Instant> count(String key, int limit) {
		Instant now = clock.instant();
		Count count = jdbc.sql("""
				INSERT INTO %1$s AS a (key_hash, %2$s, window_start) VALUES (:key, 1, :now)
				ON CONFLICT (key_hash) DO UPDATE SET
				    %2$s = CASE WHEN a.window_start > :expired AND a.%2$s > 0 THEN a.%2$s + 1 ELSE 1 END,
				    window_start = CASE WHEN a.window_start > :expired AND a.%2$s > 0 THEN a.window_start ELSE :now END
				RETURNING %2$s AS attempts, window_start
				""".formatted(table, column))
			.param("key", Secrets.hash(key))
			.param("now", utc(now))
			.param("expired", utc(now.minus(window)))
			.query((rs, _) -> new Count(rs.getInt("attempts"), instant(rs, "window_start")))
			.single();
		return (count.attempts() > limit) ? Optional.of(count.windowStart().plus(window)) : Optional.empty();
	}

	/** Takes one attempt back. */
	void uncount(String key) {
		// One statement: two attempts that end together would both see the other's.
		jdbc.sql("UPDATE %1$s SET %2$s = %2$s - 1 WHERE key_hash = ? AND %2$s > 0".formatted(table, column))
			.param(Secrets.hash(key))
			.update();
	}

	void forget(String key) {
		jdbc.sql("DELETE FROM %s WHERE key_hash = ?".formatted(table)).param(Secrets.hash(key)).update();
	}

	void deleteExpired() {
		jdbc.sql("DELETE FROM %s WHERE window_start <= ?".formatted(table))
			.param(utc(clock.instant().minus(window)))
			.update();
	}

	/**
	 * The answer to an attempt over the limit: 429 with {@code Retry-After}.
	 * @param reason what there were too many of
	 */
	ErrorResponseException refusal(String reason, Instant blockedUntil) {
		// Rounded up, so that a client that waits as told is let in.
		long seconds = Math.max(1, Duration.between(clock.instant(), blockedUntil).toSeconds() + 1);
		var ex = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, ProblemDetail.forStatusAndDetail(
				HttpStatus.TOO_MANY_REQUESTS, "%s; try again in %d seconds".formatted(reason, seconds)), null);
		ex.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
		return ex;
	}

	private record Count(int attempts, Instant windowStart) {
	}

}
