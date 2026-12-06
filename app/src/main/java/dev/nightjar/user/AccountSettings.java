package dev.nightjar.user;

import jakarta.validation.constraints.NotNull;

/** What a user may change about their account. */
record AccountSettings(@NotNull @IanaTimeZone String timeZone) {
}
