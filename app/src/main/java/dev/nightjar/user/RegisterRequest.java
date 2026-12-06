package dev.nightjar.user;

import java.time.ZoneId;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * BCrypt ignores everything past 72 bytes, so longer passwords are refused.
 * @param timeZone optional; the registration page sends the browser's
 */
record RegisterRequest(@NotBlank @Email @Size(max = 254) String email,
		@NotNull @Size(min = 10) @MaxUtf8Bytes(72) String password, @IanaTimeZone String timeZone) {

	RegisterRequest {
		email = (email != null) ? email.strip() : null;
		timeZone = (timeZone != null && !timeZone.isBlank()) ? timeZone : null;
	}

	ZoneId zone() {
		return (timeZone != null) ? ZoneId.of(timeZone) : UserAccounts.UTC;
	}

}
