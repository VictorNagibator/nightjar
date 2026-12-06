package dev.nightjar.statuspage;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import dev.nightjar.monitor.MonitorState;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.stats.UptimeHistory;
import dev.nightjar.user.UserTimeZones;

import org.springframework.stereotype.Component;

/**
 * Public pages as recently computed, by address. A page costs a statistics query per
 * monitor, and anyone may ask for it, so each instance computes it at most once per
 * cache period. Unknown addresses are remembered too. Changes by the owner show at once
 * on the instance that made them and within the period elsewhere.
 */
@Component
class PublicStatusCache {

	/** Days of the uptime strip. */
	static final int DAYS = 90;

	/** Beyond this many addresses the cache starts over, so that probing cannot fill memory. */
	private static final int MAX_ENTRIES = 1000;

	private final Map<String, Entry> entries = new ConcurrentHashMap<>();

	private final StatusPages pages;

	private final Monitors monitors;

	private final UptimeHistory uptime;

	private final UserTimeZones timeZones;

	private final StatusPageProperties properties;

	private final Clock clock;

	PublicStatusCache(StatusPages pages, Monitors monitors, UptimeHistory uptime, UserTimeZones timeZones,
			StatusPageProperties properties,
			Clock clock) {
		this.pages = pages;
		this.monitors = monitors;
		this.uptime = uptime;
		this.timeZones = timeZones;
		this.properties = properties;
		this.clock = clock;
	}

	/** The page at this address, or empty if there is none. */
	Optional<PublicStatus> get(String slug) {
		Instant now = clock.instant();
		Entry entry = entries.get(slug);
		if (entry == null || !now.isBefore(entry.expiresAt())) {
			if (entries.size() >= MAX_ENTRIES) {
				entries.clear();
			}
			entry = new Entry(load(slug), now.plus(properties.cacheTtl()));
			entries.put(slug, entry);
		}
		return entry.status();
	}

	void evict(String slug) {
		entries.remove(slug);
	}

	private Optional<PublicStatus> load(String slug) {
		return pages.findBySlug(slug).map((page) -> {
			Map<Long, Boolean> showUrl = pages.entries(page.id())
				.stream()
				.collect(Collectors.toMap(StatusPage.Entry::monitorId, StatusPage.Entry::showUrl));
			// Scoped to the owner: a monitor that changed hands is not shown.
			List<MonitorState> shown = monitors.findOwned(page.userId(), showUrl.keySet());
			// The owner's days, the same for every visitor, so that the page can be cached.
			ZoneId zone = timeZones.of(page.userId());
			List<PublicStatus.Service> services = shown.stream()
				.map((monitor) -> PublicStatus.Service.of(monitor, showUrl.get(monitor.id()),
						uptime.lastDays(monitor.id(), DAYS, zone)))
				.toList();
			return PublicStatus.of(page.title(), clock.instant(), zone.getId(), DAYS, services);
		});
	}

	private record Entry(Optional<PublicStatus> status, Instant expiresAt) {
	}

}
