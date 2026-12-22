package dev.nightjar.statuspage;

import java.util.List;

import org.springframework.stereotype.Component;

/**
 * Changes status pages and drops the public copies that the changes make out of date, for
 * the pages and the API alike. Not transactional, so that a copy is dropped only once the
 * change is committed: one made in between would hold the old state.
 */
@Component
class StatusPageEditor {

	private final StatusPages pages;

	private final PublicStatusCache cache;

	StatusPageEditor(StatusPages pages, PublicStatusCache cache) {
		this.pages = pages;
		this.cache = cache;
	}

	StatusPage create(long userId, String title, String slug, List<StatusPage.Entry> entries) {
		StatusPage page = pages.create(userId, title, slug, entries);
		// Someone may have tried the address before the page was there.
		cache.evict(slug);
		return page;
	}

	/** @return false if the user has no such page any more */
	boolean update(StatusPage page, String title, String slug, List<StatusPage.Entry> entries) {
		boolean updated = pages.update(page.userId(), page.id(), title, slug, entries);
		cache.evict(page.slug());
		cache.evict(slug);
		return updated;
	}

	void delete(StatusPage page) {
		pages.delete(page.userId(), page.id());
		cache.evict(page.slug());
	}

}
