package dev.nightjar.user;

/** Identifies the user on whose behalf the current request runs. */
public interface CurrentUser {

	long id();

}
