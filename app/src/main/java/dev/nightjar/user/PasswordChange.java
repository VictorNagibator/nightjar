package dev.nightjar.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * A new password for someone who is signed in and knows the current one.
 * @param newPassword under the same rules as at registration, see {@link RegisterRequest}
 */
record PasswordChange(@NotNull String currentPassword, @NotNull @Size(min = 10) @MaxUtf8Bytes(72) String newPassword) {
}
