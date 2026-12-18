package dev.nightjar.monitor;

/**
 * A monitor as other modules may show it: its name, address and current state.
 * @param enabled false while the owner has paused it; its status is then stale
 * @param maintenance true while planned work keeps it from being checked
 */
public record MonitorState(long id, String name, String url, MonitorStatus status, boolean enabled,
		boolean maintenance) {

	static MonitorState of(Monitor monitor, boolean maintenance) {
		return new MonitorState(monitor.getId(), monitor.getName(), monitor.getUrl(), monitor.getStatus(),
				monitor.isEnabled(), maintenance);
	}

}
