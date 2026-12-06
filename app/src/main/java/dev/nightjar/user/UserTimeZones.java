package dev.nightjar.user;

import java.time.ZoneId;

/** The time zone in which each user's days start. */
public interface UserTimeZones {

	/** @return UTC for a user who never chose one, or who no longer exists */
	ZoneId of(long userId);

}
