package dev.nightjar.monitor;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import com.jayway.jsonpath.JsonPath;
import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
@Transactional
class MaintenanceTests {

	private static final String PATH = "/api/v1/maintenance";

	private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	CurrentUser currentUser;

	@Autowired
	Monitors monitors;

	@Autowired
	MaintenanceWindows windows;

	@Autowired
	EntityManager entityManager;

	private long monitor;

	@BeforeEach
	void createMonitor() {
		monitor = insertMonitor(currentUser.id());
	}

	@Test
	void plansAndCallsOffAWindow() throws Exception {
		Instant start = now.plus(Duration.ofHours(1));
		Instant end = now.plus(Duration.ofHours(2));

		String body = plan(start, end, monitor).andExpect(status().isCreated())
			.andExpect(jsonPath("$.startsAt").value(start.toString()))
			.andExpect(jsonPath("$.endsAt").value(end.toString()))
			.andExpect(jsonPath("$.monitors[0].name").value("Shop"))
			.andReturn()
			.getResponse()
			.getContentAsString();

		mvc.perform(get(PATH)).andExpect(jsonPath("$[0].title").value("Upgrade"));
		int id = JsonPath.read(body, "$.id");
		mvc.perform(delete(PATH + "/" + id).with(xsrf())).andExpect(status().isNoContent());
		mvc.perform(get(PATH + "/" + id)).andExpect(status().isNotFound());
	}

	@Test
	void refusesWindowsThatMakeNoSense() throws Exception {
		plan(null, now.minusSeconds(60), monitor).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail").value(containsString("in the future")));
		plan(now.plusSeconds(120), now.plusSeconds(60), monitor).andExpect(status().isBadRequest());
		plan(null, now.plus(Duration.ofDays(31)), monitor).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail").value(containsString("30 days")));
		plan(now.plus(Duration.ofDays(400)), now.plus(Duration.ofDays(401)), monitor)
			.andExpect(status().isBadRequest());
	}

	/** PostgreSQL cannot store the NUL character at all. */
	@Test
	void refusesControlCharactersInTheTitle() throws Exception {
		mvc.perform(post(PATH).with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("""
				{"title": "Up\\u0000grade", "endsAt": "%s", "monitorIds": [%d]}"""
			.formatted(now.plusSeconds(3_600), monitor))).andExpect(status().isBadRequest());
	}

	/** Each would be a parameter of a query, of which PostgreSQL takes 65,535. */
	@Test
	void refusesAnEndlessListOfMonitors() throws Exception {
		String ids = LongStream.rangeClosed(1, 70_000).mapToObj(Long::toString).collect(Collectors.joining(","));

		mvc.perform(post(PATH).with(xsrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"title\": \"Work\", \"endsAt\": \"" + Instant.now().plusSeconds(3_600)
					+ "\", \"monitorIds\": [" + ids + "]}"))
			.andExpect(status().isBadRequest());
	}

	@Test
	void refusesMoreWindowsThanAllowed() throws Exception {
		for (int i = 0; i < 20; i++) {
			plan(null, now.plusSeconds(3_600), monitor).andExpect(status().isCreated());
		}
		plan(null, now.plusSeconds(3_600), monitor).andExpect(status().isConflict());
	}

	@Test
	void hidesOtherUsersMonitorsAndWindows() throws Exception {
		long bob = jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('bob@example.com', '!') RETURNING id")
			.query(Long.class)
			.single();
		long foreign = insertMonitor(bob);
		plan(null, now.plusSeconds(3_600), foreign).andExpect(status().isBadRequest());

		long window = windows.plan(bob, "Upgrade", null, now.plusSeconds(3_600), Set.of(foreign)).id();
		mvc.perform(get(PATH + "/" + window)).andExpect(status().isNotFound());
		mvc.perform(delete(PATH + "/" + window).with(xsrf())).andExpect(status().isNotFound());
	}

	@Test
	void checksNothingUntilTheMaintenanceEnds() {
		long window = windows.plan(currentUser.id(), "Upgrade", null, now.plusSeconds(3_600), Set.of(monitor)).id();
		assertThat(monitors.claimDue(1_000)).extracting(CheckTarget::monitorId).doesNotContain(monitor);

		windows.end(currentUser.id(), window);

		assertThat(monitors.claimDue(1_000)).extracting(CheckTarget::monitorId).contains(monitor);
	}

	/** Once a day would otherwise leave the site unchecked for up to a day after the work. */
	@Test
	void checksRightAfterTheMaintenanceWhateverTheInterval() {
		jdbc.sql("UPDATE monitors SET interval_sec = 86400 WHERE id = ?").param(monitor).update();
		Instant end = now.plusSeconds(7_200);
		windows.plan(currentUser.id(), "Upgrade", now.plusSeconds(3_600), end, Set.of(monitor));
		monitors.claimDue(1_000);
		monitors.recordOutcome(target(), new CheckOutcome(now, null));
		entityManager.flush();

		assertThat(nextCheckAt()).isEqualTo(end);

		jdbc.sql("UPDATE monitors SET next_check_at = ? WHERE id = ?")
			.params(utc(now.plus(Duration.ofDays(1))), monitor)
			.update();
		Instant sooner = now.plusSeconds(600);
		windows.plan(currentUser.id(), "Restart", null, sooner, Set.of(monitor));
		assertThat(nextCheckAt()).isEqualTo(sooner);
	}

	@Test
	void dropsTheResultOfACheckThatRanDuringMaintenance() {
		window(-600, 600);

		assertThat(monitors.recordOutcome(target(), new CheckOutcome(now, "Timeout"))).isEmpty();
		assertThat(monitors.recordOutcome(target(), new CheckOutcome(now.minusSeconds(601), "Timeout"))).isPresent();
	}

	/** The next check may be planned a whole interval ahead. */
	@Test
	void checksAgainAtTheEndOfTheMaintenanceThatACheckFellInto() {
		planNextCheckInADay();
		window(-600, 600);

		monitors.recordOutcome(target(), new CheckOutcome(now, "Timeout"));
		entityManager.flush();

		assertThat(nextCheckAt()).isEqualTo(now.plusSeconds(600));
	}

	/** A checker whose clock is behind reports a check after the maintenance as one during it. */
	@Test
	void checksAgainSoonWhenTheMaintenanceIsOverByTheTimeOfTheReport() {
		planNextCheckInADay();
		window(-600, -1);

		assertThat(monitors.recordOutcome(target(), new CheckOutcome(now.minusSeconds(2), null))).isEmpty();
		entityManager.flush();

		assertThat(nextCheckAt()).isBetween(now.plus(Monitor.RECHECK_DELAY), now.plusSeconds(60));
	}

	@Test
	void startsCountingFailuresAgainAfterTheMaintenance() {
		monitors.recordOutcome(target(), new CheckOutcome(now.minusSeconds(700), "Timeout"));
		monitors.recordOutcome(target(), new CheckOutcome(now.minusSeconds(685), "Timeout"));
		window(-600, -60);

		monitors.recordOutcome(target(), new CheckOutcome(now.minusSeconds(50), "Timeout"));
		monitors.recordOutcome(target(), new CheckOutcome(now.minusSeconds(35), "Timeout"));
		assertThat(incidents()).isZero();
		monitors.recordOutcome(target(), new CheckOutcome(now.minusSeconds(20), "Timeout"));

		assertThat(jdbc.sql("SELECT started_at FROM incidents WHERE monitor_id = ?")
			.param(monitor)
			.query((rs, _) -> rs.getObject(1, OffsetDateTime.class).toInstant())
			.single()).isEqualTo(now.minusSeconds(50));
	}

	private ResultActions plan(Instant start, Instant end, long monitorId) throws Exception {
		String startsAt = (start != null) ? "\"" + start + "\"" : "null";
		return mvc.perform(post(PATH).with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("""
				{"title": "Upgrade", "startsAt": %s, "endsAt": "%s", "monitorIds": [%d]}"""
			.formatted(startsAt, end, monitorId)));
	}

	/** Seconds from now; may lie in the past, unlike windows that users plan. */
	private void window(int start, int end) {
		long id = jdbc.sql("""
				INSERT INTO maintenance_windows (user_id, title, starts_at, ends_at)
				VALUES (?, 'Upgrade', ?, ?) RETURNING id""")
			.params(currentUser.id(), utc(now.plusSeconds(start)), utc(now.plusSeconds(end)))
			.query(Long.class)
			.single();
		jdbc.sql("INSERT INTO maintenance_window_monitors VALUES (?, ?)").params(id, monitor).update();
	}

	private CheckTarget target() {
		return new CheckTarget(monitor, "https://example.com", CheckMethod.GET, 10_000, 200, null, null);
	}

	private void planNextCheckInADay() {
		jdbc.sql("UPDATE monitors SET interval_sec = 86400, next_check_at = ? WHERE id = ?")
			.params(utc(now.plus(Duration.ofDays(1))), monitor)
			.update();
	}

	private Instant nextCheckAt() {
		return jdbc.sql("SELECT next_check_at FROM monitors WHERE id = ?")
			.param(monitor)
			.query((rs, _) -> rs.getObject(1, OffsetDateTime.class).toInstant())
			.single();
	}

	private int incidents() {
		return jdbc.sql("SELECT count(*) FROM incidents WHERE monitor_id = ?").param(monitor).query(Integer.class).single();
	}

	private long insertMonitor(long userId) {
		return jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Shop', 'https://example.com') RETURNING id")
			.param(userId)
			.query(Long.class)
			.single();
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}
