package dev.nightjar.statuspage;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Status pages and the monitors on them. Lookups for the owner are scoped to the owner,
 * so that other users' pages look non-existent. Whether the monitors belong to the owner
 * is the caller's to check.
 */
@Component
class StatusPages {

	private static final String SELECT = """
			SELECT p.id, p.user_id, p.slug, p.title,
			       (SELECT count(*) FROM status_page_monitors m WHERE m.status_page_id = p.id)::integer AS monitor_count
			FROM status_pages p
			""";

	private final JdbcClient jdbc;

	private final StatusPageProperties properties;

	StatusPages(JdbcClient jdbc, StatusPageProperties properties) {
		this.jdbc = jdbc;
		this.properties = properties;
	}

	@Transactional(readOnly = true)
	List<StatusPage> list(long userId) {
		return jdbc.sql(SELECT + " WHERE p.user_id = ? ORDER BY lower(p.title), p.id")
			.param(userId)
			.query(StatusPage.class)
			.list();
	}

	@Transactional(readOnly = true)
	Optional<StatusPage> find(long userId, long id) {
		return jdbc.sql(SELECT + " WHERE p.id = ? AND p.user_id = ?").params(id, userId).query(StatusPage.class).optional();
	}

	@Transactional(readOnly = true)
	Optional<StatusPage> findBySlug(String slug) {
		return jdbc.sql(SELECT + " WHERE p.slug = ?").param(slug).query(StatusPage.class).optional();
	}

	@Transactional(readOnly = true)
	List<StatusPage.Entry> entries(long pageId) {
		return jdbc.sql("SELECT monitor_id, show_url FROM status_page_monitors WHERE status_page_id = ?")
			.param(pageId)
			.query(StatusPage.Entry.class)
			.list();
	}

	/**
	 * @throws StatusPageException if the user has as many pages as allowed, or the address
	 * is taken
	 */
	@Transactional
	StatusPage create(long userId, String title, String slug) {
		// Without the lock, parallel requests could all see room for one more.
		jdbc.sql("SELECT id FROM users WHERE id = ? FOR NO KEY UPDATE").param(userId).query(Long.class).single();
		long count = jdbc.sql("SELECT count(*) FROM status_pages WHERE user_id = ?")
			.param(userId)
			.query(Long.class)
			.single();
		if (count >= properties.maxPerUser()) {
			throw StatusPageException.limitReached(properties.maxPerUser());
		}
		long id = jdbc.sql("""
				INSERT INTO status_pages (user_id, slug, title) VALUES (?, ?, ?)
				ON CONFLICT (slug) DO NOTHING
				RETURNING id
				""").params(userId, slug, title).query(Long.class).optional().orElseThrow(StatusPageException::slugTaken);
		return new StatusPage(id, userId, slug, title, 0);
	}

	/**
	 * Replaces the page's settings and its monitors.
	 * @return false if the user has no such page
	 * @throws StatusPageException if the address is taken by another page
	 */
	@Transactional
	boolean update(long userId, long id, String title, String slug, Collection<StatusPage.Entry> entries) {
		int updated;
		try {
			updated = jdbc.sql("UPDATE status_pages SET title = ?, slug = ?, updated_at = now() WHERE id = ? AND user_id = ?")
				.params(title, slug, id, userId)
				.update();
		}
		catch (DuplicateKeyException ex) {
			throw StatusPageException.slugTaken();
		}
		if (updated == 0) {
			return false;
		}
		jdbc.sql("DELETE FROM status_page_monitors WHERE status_page_id = ?").param(id).update();
		for (StatusPage.Entry entry : entries) {
			jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id, show_url) VALUES (?, ?, ?)")
				.params(id, entry.monitorId(), entry.showUrl())
				.update();
		}
		return true;
	}

	/** @return false if the user has no such page */
	@Transactional
	boolean delete(long userId, long id) {
		return jdbc.sql("DELETE FROM status_pages WHERE id = ? AND user_id = ?").params(id, userId).update() > 0;
	}

}
