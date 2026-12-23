package dev.nightjar;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The pages and the fragments that htmx loads into them. */
@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
@Transactional
class PageTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	CurrentUser currentUser;

	private long monitor;

	@BeforeEach
	void createMonitor() {
		monitor = insertMonitor(currentUser.id(), "Shop");
		Instant checked = Instant.now().minusSeconds(30);
		jdbc.sql("""
				INSERT INTO check_results (monitor_id, checked_at, covers_until, success, http_status, latency_ms)
				VALUES (?, ?, ?, true, 200, 120)""")
			.params(monitor, utc(checked), utc(checked.plusSeconds(120)))
			.update();
		jdbc.sql("""
				INSERT INTO incidents (monitor_id, started_at, resolved_at, resolution, cause)
				VALUES (?, ?, ?, 'RECOVERED', 'Connection failed')""")
			.params(monitor, utc(checked.minusSeconds(600)), utc(checked.minusSeconds(400)))
			.update();
	}

	@Test
	void listsMonitorsAndTheirUptime() throws Exception {
		mvc.perform(get("/"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
			.andExpect(content().string(allOf(containsString("Shop"), containsString("1 of 50"),
					containsString("/monitors/uptime-summary?id=" + monitor))));

		mvc.perform(htmx(get("/monitors/uptime-summary")).param("id", String.valueOf(monitor)))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("id=\"uptime-day-" + monitor + "\""),
					containsString("hx-swap-oob=\"true\""), containsString("%"))));
	}

	@Test
	void createsAMonitorFromTheForm() throws Exception {
		mvc.perform(htmx(post("/monitors")).with(xsrf()).param("name", "").param("url", "ftp://example.com"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(allOf(containsString("Name:"), containsString("URL:"))));

		mvc.perform(htmx(post("/monitors")).with(xsrf())
			.param("name", "Blog")
			.param("url", "https://example.org")
			.param("intervalSec", "300"))
			.andExpect(status().isOk())
			.andExpect(header().string("HX-Redirect", containsString("/monitors/")));

		assertThat(jdbc.sql("SELECT interval_sec FROM monitors WHERE name = 'Blog'").query(Integer.class).single())
			.isEqualTo(300);
	}

	@Test
	void keepsTheOptionsOfAFormWithErrors() throws Exception {
		mvc.perform(htmx(post("/monitors")).with(xsrf())
			.param("name", "Blog")
			.param("url", "nope")
			.param("intervalSec", "3600")
			.param("method", "HEAD")
			.param("timeoutMs", "20000")
			.param("expectedStatus", "301"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(allOf(containsString("<details open=\"open\">"),
					containsString("selected=\"selected\">1 h</option>"),
					containsString("value=\"HEAD\" selected=\"selected\""), containsString("value=\"20000\""),
					containsString("value=\"301\""))));
	}

	@Test
	void setsTheTextsToCheckFromTheForms() throws Exception {
		mvc.perform(htmx(post("/monitors")).with(xsrf())
			.param("name", "Docs")
			.param("url", "https://example.org")
			.param("method", "HEAD")
			.param("expectedText", "Welcome"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("A HEAD response has no body")));

		mvc.perform(htmx(post("/monitors")).with(xsrf())
			.param("name", "Docs")
			.param("url", "https://example.org")
			.param("expectedText", "Welcome")
			.param("forbiddenText", ""))
			.andExpect(status().isOk());
		long id = jdbc.sql("SELECT id FROM monitors WHERE name = 'Docs'").query(Long.class).single();
		assertThat(jdbc.sql("SELECT forbidden_text FROM monitors WHERE id = ?").param(id).query(String.class).list())
			.containsExactly((String) null);

		mvc.perform(get("/monitors/{id}", id))
			.andExpect(content().string(containsString("value=\"Welcome\"")));
		mvc.perform(htmx(post("/monitors/{id}", id)).with(xsrf())
			.param("name", "Docs")
			.param("url", "https://example.org")
			.param("method", "GET")
			.param("intervalSec", "60")
			.param("timeoutMs", "10000")
			.param("expectedStatus", "200")
			.param("expectedText", "")
			.param("forbiddenText", "Error")
			.param("enabled", "true"))
			.andExpect(status().isOk());
		mvc.perform(get("/monitors/{id}", id))
			.andExpect(content().string(allOf(containsString("value=\"Error\""),
					not(containsString("value=\"Welcome\"")))));
	}

	@Test
	void showsAMonitor() throws Exception {
		mvc.perform(get("/monitors/{id}", monitor))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Shop"), containsString("/monitors/" + monitor + "/stats-panel"),
					containsString("Pause"))));
		mvc.perform(htmx(get("/monitors/{id}/incidents-panel", monitor)))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Recovered"), containsString("3m 20s"))));
		mvc.perform(htmx(get("/monitors/{id}/checks-panel", monitor)))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("OK"), containsString("120"))));
	}

	@ParameterizedTest
	@ValueSource(strings = { "24h", "7d", "30d", "90d" })
	void drawsStatisticsForEachRange(String range) throws Exception {
		mvc.perform(htmx(get("/monitors/{id}/stats-panel", monitor)).param("range", range))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Last 90 days"), containsString("data-latency-chart"),
					containsString("aria-pressed=\"true\""), containsString("class=\"cell good\""),
					containsString("range=" + range))));
	}

	@Test
	void pausesResumesAndDeletes() throws Exception {
		mvc.perform(htmx(post("/monitors/{id}/pause", monitor)).with(xsrf()))
			.andExpect(status().isNoContent())
			.andExpect(header().string("HX-Redirect", "/monitors/" + monitor));
		mvc.perform(get("/monitors/{id}", monitor)).andExpect(content().string(containsString("Paused")));

		mvc.perform(htmx(post("/monitors/{id}/resume", monitor)).with(xsrf())).andExpect(status().isNoContent());
		mvc.perform(get("/monitors/{id}", monitor)).andExpect(content().string(not(containsString("Paused"))));

		mvc.perform(htmx(delete("/monitors/{id}", monitor)).with(xsrf()))
			.andExpect(header().string("HX-Redirect", "/"));
		mvc.perform(get("/monitors/{id}", monitor)).andExpect(status().isNotFound());
	}

	@Test
	void plansMaintenanceInTheUsersTimeZone() throws Exception {
		jdbc.sql("UPDATE users SET time_zone = 'Asia/Tokyo' WHERE id = ?").param(currentUser.id()).update();
		LocalDateTime end = LocalDateTime.now(ZoneId.of("Asia/Tokyo")).plusHours(2).truncatedTo(ChronoUnit.MINUTES);

		mvc.perform(htmx(post("/maintenance")).with(xsrf()).param("title", "Upgrade").param("endsAt", "soon"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("Ends: not a date and time")));
		mvc.perform(htmx(post("/maintenance")).with(xsrf()).param("title", "").param("endsAt", end.toString()))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("Title:")));
		mvc.perform(htmx(post("/maintenance")).with(xsrf()).param("title", "Up\0grade").param("endsAt", end.toString()))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("Title: must not contain control characters")));
		mvc.perform(htmx(post("/maintenance")).with(xsrf()).param("title", "Upgrade").param("endsAt", end.toString()))
			.andExpect(status().isBadRequest())
			.andExpect(content().string(containsString("Choose at least one monitor")));
		mvc.perform(htmx(post("/maintenance")).with(xsrf())
			.param("title", "Upgrade")
			.param("startsAt", "")
			.param("endsAt", end.toString())
			.param("monitor", String.valueOf(monitor)))
			.andExpect(status().isOk())
			.andExpect(header().string("HX-Redirect", "/maintenance"));

		String endsAt = end.atZone(ZoneId.of("Asia/Tokyo")).toInstant().toString();
		mvc.perform(get("/maintenance"))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Upgrade"), containsString("Running"),
					containsString("datetime=\"" + endsAt + "\""), containsString("End now"))));
		mvc.perform(get("/monitors/{id}", monitor))
			.andExpect(content().string(allOf(containsString("class=\"status maintenance\""), containsString(endsAt))));
		mvc.perform(get("/")).andExpect(content().string(containsString("class=\"status maintenance\"")));

		long window = jdbc.sql("SELECT id FROM maintenance_windows").query(Long.class).single();
		mvc.perform(htmx(delete("/maintenance/{id}", window)).with(xsrf())).andExpect(status().isNoContent());
		mvc.perform(get("/maintenance")).andExpect(content().string(containsString("Over")));
		mvc.perform(get("/")).andExpect(content().string(not(containsString("class=\"status maintenance\""))));
	}

	@Test
	void hidesOtherUsersMonitors() throws Exception {
		long bob = jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('bob@example.com', '!') RETURNING id")
			.query(Long.class)
			.single();
		long foreign = insertMonitor(bob, "Secret");

		mvc.perform(get("/monitors/{id}", foreign).accept(MediaType.TEXT_HTML))
			.andExpect(status().isNotFound());
		mvc.perform(htmx(get("/monitors/{id}/stats-panel", foreign))).andExpect(status().isNotFound());
		mvc.perform(htmx(get("/monitors/{id}/incidents-panel", foreign))).andExpect(status().isNotFound());
		mvc.perform(htmx(get("/monitors/{id}/checks-panel", foreign))).andExpect(status().isNotFound());
		mvc.perform(htmx(get("/monitors/uptime-summary")).param("id", String.valueOf(foreign)))
			.andExpect(status().isNotFound());
		mvc.perform(get("/")).andExpect(content().string(not(containsString("Secret"))));
	}

	/** A malformed address is the visitor's mistake, shown as a page like any other. */
	@Test
	void showsBadRequestsAsAPage() throws Exception {
		mvc.perform(get("/monitors/{id}", "shop").accept(MediaType.TEXT_HTML))
			.andExpect(status().isBadRequest())
			.andExpect(content().string(containsString("Bad request")));
		mvc.perform(htmx(get("/monitors/uptime-summary")).param("id", "shop"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
	}

	@Test
	void showsDailyUptimeInTheUsersTimeZone() throws Exception {
		jdbc.sql("UPDATE users SET time_zone = 'America/New_York' WHERE id = ?").param(currentUser.id()).update();
		ZoneId zone = ZoneId.of("America/New_York");
		Instant today = LocalDate.now(zone).atStartOfDay(zone).toInstant();

		mvc.perform(htmx(get("/monitors/{id}/stats-panel", monitor).param("range", "30d")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("data-start=\"" + today + "\"")));
		mvc.perform(get("/monitors/{id}", monitor))
			.andExpect(content().string(containsString("data-time-zone=\"America/New_York\"")));
	}

	@Test
	void changesTheTimeZoneOnTheAccountPage() throws Exception {
		long userId = currentUser.id();
		mvc.perform(get("/account"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("<option value=\"UTC\" selected=\"selected\">UTC</option>")));

		mvc.perform(htmx(post("/account")).with(xsrf()).param("timeZone", "Europe/Lisbon"))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Saved"),
					containsString("<option value=\"Europe/Lisbon\" selected=\"selected\">"))));
		mvc.perform(htmx(post("/account")).with(xsrf()).param("timeZone", "Atlantis/Capital"))
			.andExpect(status().isUnprocessableContent());

		assertThat(jdbc.sql("SELECT time_zone FROM users WHERE id = ?").param(userId).query(String.class)
			.single()).isEqualTo("Europe/Lisbon");
	}

	@Test
	void showsTheAlertSettings() throws Exception {
		mvc.perform(get("/settings"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Telegram alerts are not set up on this server")));
	}

	private long insertMonitor(long userId, String name) {
		return jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, ?, 'https://example.com') RETURNING id")
			.params(userId, name)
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
