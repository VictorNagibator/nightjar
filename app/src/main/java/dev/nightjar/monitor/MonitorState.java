package dev.nightjar.monitor;

/**
 * A monitor as other modules may show it: its name, address and current state.
 * @param enabled false while the owner has paused it; its status is then stale
 */
public record MonitorState(long id, String name, String url, MonitorStatus status, boolean enabled) {

	static MonitorState of(Monitor monitor) {
		return new MonitorState(monitor.getId(), monitor.getName(), monitor.getUrl(), monitor.getStatus(),
				monitor.isEnabled());
	}

}
