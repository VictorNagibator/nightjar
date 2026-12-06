package dev.nightjar.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The same rules as at registration, see {@link RegisterRequest}. */
record NewPassword(String token, @NotNull @Size(min = 10) @MaxUtf8Bytes(72) String password) {
}
