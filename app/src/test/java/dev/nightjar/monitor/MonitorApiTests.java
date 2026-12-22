package dev.nightjar.monitor;

import java.time.OffsetDateTime;

import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.user.WithUser;
import jakarta.persistence.EntityManager;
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
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
@Transactional
class MonitorApiTests {

	private static final String MINIMAL = """
			{"name": "Example", "url": "https://example.com"}""";

	private static final String FULL = """
			{"name": "Renamed", "url": "https://example.org", "method": "HEAD", "intervalSec": 300,
			 "timeoutMs": 5000, "expectedStatus": 204, "enabled": false}""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	EntityManager entityManager;

	@Test
	void createsWithDefaultsAndReadsBack() throws Exception {
		String location = create();

		mvc.perform(get(location))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Example"))
			.andExpect(jsonPath("$.method").value("GET"))
			.andExpect(jsonPath("$.intervalSec").value(60))
			.andExpect(jsonPath("$.timeoutMs").value(10_000))
			.andExpect(jsonPath("$.expectedStatus").value(200))
			.andExpect(jsonPath("$.enabled").value(true))
			.andExpect(jsonPath("$.status").value("PENDING"))
			.andExpect(jsonPath("$.certificate").doesNotExist());
	}

	@Test
	void showsTheCertificateOfTheSite() throws Exception {
		String location = create();
		jdbc.sql("""
				UPDATE monitors SET certificate_host = 'example.com', certificate_expires_at = :expiresAt,
				    certificate_warned_days = 14, certificate_warned_host = 'example.com',
				    certificate_warned_expires_at = :expiresAt
				WHERE id = :id""")
			.param("expiresAt", OffsetDateTime.parse("2027-01-31T12:00:00Z"))
			.param("id", idOf(location))
			.update();
		// Otherwise the monitor would be read as created, from the persistence context.
		entityManager.clear();

		mvc.perform(get(location))
			.andExpect(jsonPath("$.certificate.host").value("example.com"))
			.andExpect(jsonPath("$.certificate.expiresAt").value("2027-01-31T12:00:00Z"));
		mvc.perform(get("/monitors/{id}", idOf(location)))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("class=\"url certificate expiring\""),
					containsString("datetime=\"2027-01-31T12:00:00Z\""))));
	}

	@Test
	void listsNewestFirstInPages() throws Exception {
		create();
		String newest = create();

		mvc.perform(get("/api/v1/monitors").param("size", "1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.content[0].id").value(idOf(newest)))
			.andExpect(jsonPath("$.page.totalElements").value(2));
	}

	@Test
	void replacesSettings() throws Exception {
		String location = create();

		mvc.perform(put(location).with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(FULL)).andExpect(status().isOk());

		mvc.perform(get(location))
			.andExpect(jsonPath("$.name").value("Renamed"))
			.andExpect(jsonPath("$.method").value("HEAD"))
			.andExpect(jsonPath("$.enabled").value(false));
	}

	@Test
	void keepsTheTextsToCheck() throws Exception {
		String location = mvc.perform(post("/api/v1/monitors").with(xsrf()).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"name": "Shop", "url": "https://example.com", "expectedText": "Add to cart",
						 "forbiddenText": "Out of order"}"""))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getHeader("Location");

		mvc.perform(get(location))
			.andExpect(jsonPath("$.expectedText").value("Add to cart"))
			.andExpect(jsonPath("$.forbiddenText").value("Out of order"));

		// A replacement without them no longer checks them.
		mvc.perform(put(location).with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("""
				{"name": "Shop", "url": "https://example.com", "method": "GET", "intervalSec": 60,
				 "timeoutMs": 10000, "expectedStatus": 200, "expectedText": "", "enabled": true}"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.expectedText").doesNotExist())
			.andExpect(jsonPath("$.forbiddenText").doesNotExist());
	}

	@Test
	void refusesTextsThatCannotBeChecked() throws Exception {
		mvc.perform(post("/api/v1/monitors").with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("""
				{"name": "Shop", "url": "https://example.com", "method": "HEAD", "expectedText": "Welcome"}"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[*].field").value(hasItem("textCheckable")));
		mvc.perform(post("/api/v1/monitors").with(xsrf()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\": \"Shop\", \"url\": \"https://example.com\", \"forbiddenText\": \""
						+ "x".repeat(201) + "\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[*].field").value(hasItem("forbiddenText")));
	}

	@Test
	void updateRequiresEveryField() throws Exception {
		mvc.perform(put(create()).with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(MINIMAL))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[*].field").value(hasItem("enabled")));
	}

	@Test
	void deletes() throws Exception {
		String location = create();

		mvc.perform(delete(location).with(xsrf())).andExpect(status().isNoContent());

		mvc.perform(get(location)).andExpect(status().isNotFound());
	}

	@Test
	void reportsInvalidFieldsAsProblemDetail() throws Exception {
		mvc.perform(post("/api/v1/monitors").with(xsrf()).contentType(MediaType.APPLICATION_JSON).content("""
				{"name": " ", "url": "file:///etc/passwd", "intervalSec": 1}"""))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(3))
			.andExpect(jsonPath("$.errors[*].field").value(hasItem("url")));
	}

	@ParameterizedTest
	@ValueSource(strings = { "{", "{\"name\": \"a\", \"url\": \"https://example.com\", \"method\": \"DELETE\"}" })
	void rejectsUnreadableBody(String body) throws Exception {
		mvc.perform(post("/api/v1/monitors").with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void rejectsOversizedPage() throws Exception {
		mvc.perform(get("/api/v1/monitors").param("size", "101")).andExpect(status().isBadRequest());
	}

	/** The history endpoints add one to the limit; it must never get near overflowing. */
	@ParameterizedTest
	@ValueSource(strings = { "checks?limit=0", "checks?limit=501", "checks?limit=2147483647",
			"incidents?limit=0", "incidents?limit=501", "incidents?limit=2147483647" })
	void rejectsHistoryLimitsOutOfRange(String query) throws Exception {
		mvc.perform(get(create() + "/" + query))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void hidesMonitorsOfOtherUsers() throws Exception {
		long otherUser = jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('other@example.com', '!') RETURNING id")
			.query(Long.class)
			.single();
		long id = jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Secret', 'https://example.com') RETURNING id")
			.param(otherUser)
			.query(Long.class)
			.single();
		String location = "/api/v1/monitors/" + id;

		mvc.perform(get(location))
			.andExpect(status().isNotFound())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
		mvc.perform(put(location).with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(FULL))
			.andExpect(status().isNotFound());
		mvc.perform(delete(location).with(xsrf())).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/monitors")).andExpect(jsonPath("$.page.totalElements").value(0));
	}

	@Test
	void limitsMonitorsPerUser() throws Exception {
		long userId = jdbc.sql("SELECT id FROM users WHERE email = 'user@example.com'").query(Long.class).single();
		for (int i = 0; i < 49; i++) {
			jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Filler', 'https://example.com')")
				.param(userId)
				.update();
		}

		create();
		mvc.perform(post("/api/v1/monitors").with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(MINIMAL))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
	}

	private String create() throws Exception {
		return mvc.perform(post("/api/v1/monitors").with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(MINIMAL))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getHeader("Location");
	}

	private static int idOf(String location) {
		return Integer.parseInt(location.substring(location.lastIndexOf('/') + 1));
	}

}
