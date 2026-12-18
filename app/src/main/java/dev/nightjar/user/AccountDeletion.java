package dev.nightjar.user;

/**
 * Published in the transaction that deletes an account, just before the account and all
 * that belongs to it go.
 */
public record AccountDeletion(long userId) {
}
