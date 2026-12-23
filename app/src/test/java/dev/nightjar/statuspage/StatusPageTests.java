package dev.nightjar.statuspage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
@Transactional
class StatusPageTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	CurrentUser currentUser;

	/** Unique per test: public pages are cached across tests by address. */
	private String slug;

	private long shop;

	private long blog;

	@BeforeEach
	void createMonitors() {
		slug = "acme-" + UUID.randomUUID().toString().substring(0, 8);
		shop = insertMonitor(currentUser.id(), "Shop", "https://shop.example.com/health");
		blog = insertMonitor(currentUser.id(), "Blog", "https://blog.example.com/");
		Instant checked = Instant.now().minusSeconds(30);
		jdbc.sql("""
				INSERT INTO check_results (monitor_id, checked_at, covers_until, success, http_status, latency_ms)
				VALUES (?, ?, ?, true, 200, 120)""")
			.params(shop, utc(checked), utc(checked.plusSeconds(120)))
			.update();
		jdbc.sql("UPDATE monitors SET status = 'UP' WHERE id = ?").param(shop).update();
	}

	@Test
	void createsAPage() throws Exception {
		mvc.perform(htmx(post("/status-pages")).with(xsrf()).param("title", " ").param("slug", "-x"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(allOf(containsString("Title:"), containsString("Address: use 3 to 40"))));

		mvc.perform(htmx(post("/status-pages")).with(xsrf()).param("title", "Acme").param("slug", slug.toUpperCase()))
			.andExpect(status().isOk())
			.andExpect(header().string("HX-Redirect", containsString("/status-pages/")));
		assertThat(jdbc.sql("SELECT slug FROM status_pages WHERE title = 'Acme'").query(String.class).single())
			.isEqualTo(slug);

		mvc.perform(htmx(post("/status-pages")).with(xsrf()).param("title", "Again").param("slug", slug))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("Address: this address is taken")));

		mvc.perform(get("/status-pages"))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Acme"), containsString("/status/" + slug))));
	}

	@Test
	void showsANewPageAtAnAddressTriedBefore() throws Exception {
		mvc.perform(get("/status/{slug}", slug).with(anonymous())).andExpect(status().isNotFound());

		mvc.perform(htmx(post("/status-pages")).with(xsrf()).param("title", "Acme").param("slug", slug))
			.andExpect(status().isOk());

		mvc.perform(get("/status/{slug}", slug).with(anonymous())).andExpect(status().isOk());
	}

	@Test
	void limitsPagesPerUser() throws Exception {
		for (int i = 0; i < 10; i++) {
			insertPage(currentUser.id(), slug + "-" + i);
		}
		mvc.perform(htmx(post("/status-pages")).with(xsrf()).param("title", "One more").param("slug", slug))
			.andExpect(status().isConflict())
			.andExpect(content().string(containsString("the most allowed")));
	}

	@Test
	void showsThePickedMonitorsToAnyone() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		long foreign = insertMonitor(insertUser("bob@example.com"), "Secret", "https://secret.example.com");

		mvc.perform(htmx(post("/status-pages/{id}", page)).with(xsrf())
			.param("title", "Acme status")
			.param("slug", slug)
			.param("monitor", String.valueOf(shop), String.valueOf(blog), String.valueOf(foreign))
			.param("showUrl", String.valueOf(blog)))
			.andExpect(status().isOk())
			.andExpect(header().string("HX-Redirect", "/status-pages/" + page + "?saved"));
		assertThat(jdbc.sql("SELECT monitor_id FROM status_page_monitors WHERE status_page_id = ?")
			.param(page)
			.query(Long.class)
			.list()).containsExactlyInAnyOrder(shop, blog);

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(header().string("Cache-Control", containsString("public")))
			.andExpect(header().doesNotExist("Set-Cookie"))
			.andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
			.andExpect(content().string(allOf(containsString("Acme status"), containsString("Shop"),
					containsString("Operational"), containsString("class=\"cell good\""),
					containsString("https://blog.example.com/"), containsString("All services are operating normally"))))
			.andExpect(content().string(allOf(not(containsString("shop.example.com")), not(containsString("Secret")),
					not(containsString("user@example.com")), not(containsString("Sign out")))));
	}

	@Test
	void doesNotCallUnwatchedServicesOperational() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id, show_url) VALUES (?, ?, false)")
			.params(page, shop)
			.update();
		jdbc.sql("UPDATE monitors SET enabled = false WHERE id = ?").param(shop).update();

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(content().string(allOf(containsString("Not watched"), containsString("is not known at the moment"),
					not(containsString("operating normally")))));
	}

	/** Uptime checkers and proxies ask with HEAD whether a page is there. */
	@Test
	void answersHeadRequests() throws Exception {
		insertPage(currentUser.id(), slug);

		mvc.perform(head("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(header().string("Cache-Control", containsString("public")))
			.andExpect(header().doesNotExist("Set-Cookie"));
		mvc.perform(head("/status/{slug}", "missing").with(anonymous())).andExpect(status().isNotFound());
	}

	@Test
	void countsDaysInTheOwnersTimeZone() throws Exception {
		jdbc.sql("UPDATE users SET time_zone = 'Asia/Tokyo' WHERE id = ?").param(currentUser.id()).update();
		long page = insertPage(currentUser.id(), slug);
		jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id) VALUES (?, ?)").params(page, shop).update();
		Instant today = LocalDate.now(ZoneId.of("Asia/Tokyo")).atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant();

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("data-time-zone=\"Asia/Tokyo\""),
					containsString("data-start=\"" + today + "\""), containsString("in <span>Asia/Tokyo</span> time"))));
	}

	@Test
	void reportsAnOutage() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id) VALUES (?, ?)").params(page, shop).update();
		jdbc.sql("UPDATE monitors SET status = 'DOWN' WHERE id = ?").param(shop).update();

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Some services are down"), containsString("Down"))));
	}

	/** What the work is about stays private. */
	@Test
	void showsMaintenanceInsteadOfTheStateBeforeIt() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id) VALUES (?, ?)").params(page, shop).update();
		jdbc.sql("UPDATE monitors SET status = 'DOWN' WHERE id = ?").param(shop).update();
		long window = jdbc.sql("""
				INSERT INTO maintenance_windows (user_id, title, starts_at, ends_at)
				VALUES (?, 'Replace the old server', now() - interval '1 hour', now() + interval '1 hour')
				RETURNING id""").param(currentUser.id()).query(Long.class).single();
		jdbc.sql("INSERT INTO maintenance_window_monitors VALUES (?, ?)").params(window, shop).update();

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Some services are under maintenance"),
					containsString("class=\"status maintenance\""), not(containsString("Some services are down")),
					not(containsString("Replace the old server")))));
	}

	@Test
	void showsOnlyIncidentsThatTheOwnerWroteAbout() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id) VALUES (?, ?), (?, ?)")
			.params(page, shop, page, blog)
			.update();
		insertIncident(blog, "Silent cause", "now()");
		long recent = insertIncident(shop, "Private cause", "now() - interval '6 days'");
		long old = insertIncident(shop, "Private cause", "now() - interval '8 days'");
		jdbc.sql("INSERT INTO incident_notes (incident_id, text, created_at) VALUES (?, 'Disk <full>', now()), (?, 'Old', now())")
			.params(recent, old)
			.update();

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Disk &lt;full&gt;"), containsString("Incident, over"),
					not(containsString("Ongoing incident")), not(containsString(">Old<")), not(containsString("cause")))));
	}

	@Test
	void doesNotSayThatACancelledIncidentIsOver() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id) VALUES (?, ?)").params(page, shop).update();
		long cancelled = insertIncident(shop, "Timeout", "now()");
		jdbc.sql("UPDATE incidents SET resolution = 'CANCELLED' WHERE id = ?").param(cancelled).update();
		jdbc.sql("INSERT INTO incident_notes (incident_id, text, created_at) VALUES (?, 'On it', now())")
			.param(cancelled)
			.update();

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("On it"), containsString("Incident, no longer tracked"),
					containsString(", tracked until "), not(containsString("Incident, over")))));
	}

	@Test
	void hidesPagesThatDoNotExist() throws Exception {
		mvc.perform(get("/status/{slug}", slug).with(anonymous())).andExpect(status().isNotFound());
		mvc.perform(get("/status/{slug}", "Not a page").with(anonymous())).andExpect(status().isNotFound());
		mvc.perform(post("/status/{slug}", slug).with(anonymous())).andExpect(status().isForbidden());
	}

	@Test
	void hidesOtherUsersPages() throws Exception {
		long foreign = insertPage(insertUser("bob@example.com"), slug);

		mvc.perform(get("/status-pages/{id}", foreign)).andExpect(status().isNotFound());
		mvc.perform(htmx(post("/status-pages/{id}", foreign)).with(xsrf()).param("title", "Mine").param("slug", slug))
			.andExpect(status().isNotFound());
		mvc.perform(htmx(delete("/status-pages/{id}", foreign)).with(xsrf())).andExpect(status().isNotFound());
		mvc.perform(get("/status-pages")).andExpect(content().string(not(containsString(slug))));
	}

	@Test
	void deletesAPage() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		mvc.perform(get("/status/{slug}", slug).with(anonymous())).andExpect(status().isOk());

		mvc.perform(htmx(delete("/status-pages/{id}", page)).with(xsrf()))
			.andExpect(status().isNoContent())
			.andExpect(header().string("HX-Redirect", "/status-pages"));

		mvc.perform(get("/status/{slug}", slug).with(anonymous())).andExpect(status().isNotFound());
	}

	@Test
	void keepsTheOrderTheOwnerChose() throws Exception {
		long page = insertPage(currentUser.id(), slug);

		// By name, Blog would come first.
		mvc.perform(htmx(post("/status-pages/{id}", page)).with(xsrf())
			.param("title", "Acme status")
			.param("slug", slug)
			.param("monitor", String.valueOf(shop), String.valueOf(blog))).andExpect(status().isOk());

		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(content().string(stringContainsInOrder("<h2>Shop</h2>", "<h2>Blog</h2>")));
		mvc.perform(get("/status-pages/{id}", page))
			.andExpect(content().string(stringContainsInOrder(">Shop</label>", ">Blog</label>")));
	}

	@Test
	void editsAPage() throws Exception {
		long page = insertPage(currentUser.id(), slug);
		jdbc.sql("INSERT INTO status_page_monitors (status_page_id, monitor_id, show_url) VALUES (?, ?, true)")
			.params(page, blog)
			.update();

		mvc.perform(get("/status-pages/{id}", page))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Shop"), containsString("Blog"),
					containsString("/status/" + slug), containsString("checked=\"checked\""))));
	}

	private long insertPage(long userId, String slug) {
		return jdbc.sql("INSERT INTO status_pages (user_id, slug, title) VALUES (?, ?, 'Acme status') RETURNING id")
			.params(userId, slug)
			.query(Long.class)
			.single();
	}

	private long insertIncident(long monitor, String cause, String resolvedAt) {
		return jdbc.sql("""
				INSERT INTO incidents (monitor_id, started_at, resolved_at, resolution, cause)
				VALUES (?, now() - interval '9 days', %s, 'RECOVERED', ?) RETURNING id""".formatted(resolvedAt))
			.params(monitor, cause)
			.query(Long.class)
			.single();
	}

	private long insertUser(String email) {
		return jdbc.sql("INSERT INTO users (email, password_hash) VALUES (?, '!') RETURNING id")
			.param(email)
			.query(Long.class)
			.single();
	}

	private long insertMonitor(long userId, String name, String url) {
		return jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, ?, ?) RETURNING id")
			.params(userId, name, url)
			.query(Long.class)
			.single();
	}

	private static MockHttpServletRequestBuilder htmx(MockHttpServletRequestBuilder request) {
		return request.header("HX-Request", "true");
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}
