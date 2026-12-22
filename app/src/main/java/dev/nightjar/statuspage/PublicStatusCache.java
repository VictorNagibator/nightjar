package dev.nightjar.statuspage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import dev.nightjar.incident.IncidentNotes;
import dev.nightjar.monitor.MonitorState;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.stats.UptimeHistory;
import dev.nightjar.user.UserTimeZones;

import org.springframework.stereotype.Component;

/**
 * Public pages as recently computed, by address. A page costs months of statistics for
 * every monitor on it, and anyone may ask for it, so each instance computes it at most
 * once per cache period, however many ask at once. Unknown addresses are remembered too,
 * apart from pages, so that probing them cannot push pages out. Changes by the owner
 * show at once on the instance that made them and within the period elsewhere.
 */
@Component
class PublicStatusCache {

	/** Days of the uptime strip. */
	static final int DAYS = 90;

	/** How long a page keeps an incident that its owner wrote about after it ended. */
	static final Duration INCIDENTS_SHOWN = Duration.ofDays(7);

	/** Pages kept, the least recently used dropped first. */
	static final int MAX_PAGES = 10_000;

	/** Unknown addresses kept, so that probing cannot fill memory. */
	static final int MAX_UNKNOWN = 1_000;

	private final Map<String, Cached> pages = lru(MAX_PAGES);

	private final Map<String, Cached> unknown = lru(MAX_UNKNOWN);

	/** Loads under way, which later requests for the same address wait for. */
	private final Map<String, CompletableFuture<Cached>> loading = new ConcurrentHashMap<>();

	private final StatusPages statusPages;

	private final Monitors monitors;

	private final UptimeHistory uptime;

	private final IncidentNotes incidents;

	private final UserTimeZones timeZones;

	private final StatusPageProperties properties;

	private final Clock clock;

	PublicStatusCache(StatusPages statusPages, Monitors monitors, UptimeHistory uptime, IncidentNotes incidents,
			UserTimeZones timeZones, StatusPageProperties properties, Clock clock) {
		this.statusPages = statusPages;
		this.monitors = monitors;
		this.uptime = uptime;
		this.incidents = incidents;
		this.timeZones = timeZones;
		this.properties = properties;
		this.clock = clock;
	}

	/** The page at this address, or empty if there is none. */
	Optional<PublicStatus> get(String slug) {
		Cached entry = cached(slug);
		if (entry != null) {
			return entry.status();
		}
		CompletableFuture<Cached> load = new CompletableFuture<>();
		CompletableFuture<Cached> running = loading.putIfAbsent(slug, load);
		if (running != null) {
			return join(running).status();
		}
		try {
			entry = new Cached(load(slug), clock.instant().plus(properties.cacheTtl()));
			keep(slug, load, entry);
			load.complete(entry);
			return entry.status();
		}
		catch (RuntimeException | Error ex) {
			load.completeExceptionally(ex);
			throw ex;
		}
		finally {
			loading.remove(slug, load);
		}
	}

	private Cached cached(String slug) {
		Instant now = clock.instant();
		Cached entry = pages.get(slug);
		if (entry == null) {
			entry = unknown.get(slug);
		}
		return (entry != null && now.isBefore(entry.expiresAt())) ? entry : null;
	}

	private static Cached join(CompletableFuture<Cached> load) {
		try {
			return load.join();
		}
		catch (CompletionException ex) {
			if (ex.getCause() instanceof RuntimeException cause) {
				throw cause;
			}
			throw ex;
		}
	}

	private static Map<String, Cached> lru(int capacity) {
		return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {

			@Override
			protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
				return size() > capacity;
			}

		});
	}

	/** Stores the entry, unless it was evicted while it was loading: it may be out of date. */
	private void keep(String slug, CompletableFuture<Cached> load, Cached entry) {
		loading.computeIfPresent(slug, (_, current) -> {
			if (current == load) {
				pages.remove(slug);
				unknown.remove(slug);
				(entry.status().isPresent() ? pages : unknown).put(slug, entry);
			}
			return current;
		});
	}

	/** To be called once the change is committed. Requests from now on see it. */
	void evict(String slug) {
		// In one step with keep, which must not store afterwards what was read before.
		loading.compute(slug, (_, _) -> {
			pages.remove(slug);
			unknown.remove(slug);
			return null;
		});
	}

	private Optional<PublicStatus> load(String slug) {
		return statusPages.findBySlug(slug).map((page) -> {
			List<StatusPage.Entry> entries = statusPages.entries(page.id());
			// Scoped to the owner: a monitor that changed hands is not shown.
			Map<Long, MonitorState> shown = monitors
				.findOwned(page.userId(), entries.stream().map(StatusPage.Entry::monitorId).toList())
				.stream()
				.collect(Collectors.toMap(MonitorState::id, Function.identity()));
			Map<Long, List<IncidentNotes.Published>> published = incidents
				.published(shown.keySet(), clock.instant().minus(INCIDENTS_SHOWN))
				.stream()
				.collect(Collectors.groupingBy(IncidentNotes.Published::monitorId));
			// The owner's days, the same for every visitor, so that the page can be cached.
			ZoneId zone = timeZones.of(page.userId());
			Map<Long, UptimeHistory.History> histories = uptime.lastDays(shown.keySet(), DAYS, zone);
			List<PublicStatus.Service> services = entries.stream()
				.filter((entry) -> shown.containsKey(entry.monitorId()))
				.map((entry) -> PublicStatus.Service.of(shown.get(entry.monitorId()), entry.showUrl(),
						histories.get(entry.monitorId()),
						published.getOrDefault(entry.monitorId(), List.of())))
				.toList();
			return PublicStatus.of(page.title(), clock.instant(), zone.getId(), DAYS, services);
		});
	}

	private record Cached(Optional<PublicStatus> status, Instant expiresAt) {
	}

}
