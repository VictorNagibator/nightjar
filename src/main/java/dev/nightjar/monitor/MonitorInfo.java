package dev.nightjar.monitor;

/** What other modules need to know to tell the owner about a monitor. */
public record MonitorInfo(long id, long userId, String name, String url) {
}
