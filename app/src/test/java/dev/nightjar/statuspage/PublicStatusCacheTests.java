package dev.nightjar.statuspage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import dev.nightjar.incident.IncidentNotes;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.stats.UptimeHistory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

class PublicStatusCacheTests {

	private final CountingPages pages = new CountingPages();

	private final PublicStatusCache cache = new PublicStatusCache(pages, mock(Monitors.class),
			mock(UptimeHistory.class), mock(IncidentNotes.class),
			(userId) -> ZoneOffset.UTC, new StatusPageProperties(10, Duration.ofSeconds(60), 120),
			Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC));

	@Test
	void probingUnknownAddressesDoesNotPushPagesOut() {
		assertThat(cache.get("real")).isPresent();

		for (int i = 0; i < 3 * PublicStatusCache.MAX_UNKNOWN; i++) {
			assertThat(cache.get("probe-" + i)).isEmpty();
		}

		assertThat(cache.get("real")).isPresent();
		assertThat(pages.lookups("real")).isEqualTo(1);
	}

	@Test
	void computesAPageOnceForRequestsThatArriveTogether() throws Exception {
		pages.release = new CountDownLatch(1);
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<Optional<PublicStatus>>> requests = new ArrayList<>();
			for (int i = 0; i < 20; i++) {
				requests.add(executor.submit(() -> cache.get("real")));
			}
			// Let them all arrive while the first is still loading.
			Thread.sleep(200);
			pages.release.countDown();

			for (Future<Optional<PublicStatus>> request : requests) {
				assertThat(request.get(5, TimeUnit.SECONDS)).isPresent();
			}
		}
		assertThat(pages.lookups("real")).isEqualTo(1);
	}

	@Test
	void doesNotKeepWhatWasReadBeforeAChange() throws Exception {
		pages.release = new CountDownLatch(1);
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<Optional<PublicStatus>> request = executor.submit(() -> cache.get("real"));
			await().atMost(Duration.ofSeconds(5)).until(() -> pages.lookups("real") == 1);

			cache.evict("real");
			pages.release.countDown();
			request.get(5, TimeUnit.SECONDS);
		}

		assertThat(cache.get("real")).isPresent();
		assertThat(pages.lookups("real")).isEqualTo(2);
	}

	/** Has a page at "real" only, and counts the lookups of each address. */
	static class CountingPages extends StatusPages {

		private final Map<String, AtomicInteger> lookups = new ConcurrentHashMap<>();

		volatile CountDownLatch release = new CountDownLatch(0);

		CountingPages() {
			super(null, null);
		}

		@Override
		Optional<StatusPage> findBySlug(String slug) {
			lookups.computeIfAbsent(slug, (key) -> new AtomicInteger()).incrementAndGet();
			try {
				release.await();
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			return slug.equals("real") ? Optional.of(new StatusPage(1, 1, slug, "Real", 0)) : Optional.empty();
		}

		@Override
		List<StatusPage.Entry> entries(long pageId) {
			return List.of();
		}

		int lookups(String slug) {
			return lookups.getOrDefault(slug, new AtomicInteger()).get();
		}

	}

}
