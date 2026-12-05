package dev.nightjar.engine;

/** The result of a check, with the request it answers. */
public record CheckReport(CheckRequest request, CheckResult result) {
}
