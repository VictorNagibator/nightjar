package dev.nightjar.statuspage;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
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
class StatusPageApiTests {

	private static final String PATH = "/api/v1/status-pages";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	CurrentUser currentUser;

	/** Random, as the cache of public pages outlives each test's transaction. */
	private String slug;

	private long shop;

	private long blog;

	@BeforeEach
	void createMonitors() {
		slug = "api-" + UUID.randomUUID().toString().substring(0, 8);
		shop = insertMonitor(currentUser.id(), "Shop");
		blog = insertMonitor(currentUser.id(), "Blog");
	}

	@Test
	void createsChangesAndDeletesAPage() throws Exception {
		String created = send(post(PATH), """
				{"title": "Acme", "slug": "%s", "monitors": [{"id": %d, "showUrl": true}, {"id": %d}]}
				""".formatted(slug.toUpperCase(), shop, blog)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.slug").value(slug))
			.andExpect(jsonPath("$.publicPath").value("/status/" + slug))
			.andExpect(jsonPath("$.monitors[*].name").value(contains("Shop", "Blog")))
			.andExpect(jsonPath("$.monitors[*].showUrl").value(contains(true, false)))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String page = PATH + "/" + JsonPath.<Integer>read(created, "$.id");
		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Acme")));

		send(put(page), "{\"title\": \"Renamed\", \"slug\": \"%s\", \"monitors\": [{\"id\": %d}]}".formatted(slug, blog))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.monitors[*].name").value(contains("Blog")));
		mvc.perform(get("/status/{slug}", slug).with(anonymous()))
			.andExpect(content().string(containsString("Renamed")));
		mvc.perform(get(PATH)).andExpect(jsonPath("$[0].title").value("Renamed"));

		mvc.perform(delete(page).with(xsrf())).andExpect(status().isNoContent());
		mvc.perform(get(page)).andExpect(status().isNotFound());
		mvc.perform(get("/status/{slug}", slug).with(anonymous())).andExpect(status().isNotFound());
	}

	@Test
	void refusesWhatCannotBeShown() throws Exception {
		long foreign = insertMonitor(insertUser(), "Secret");

		send(post(PATH), "{\"title\": \"Acme\", \"slug\": \"-x\"}").andExpect(status().isBadRequest());
		send(post(PATH), "{\"title\": \"Acme\", \"slug\": \"%s\", \"monitors\": [{\"id\": %d}]}".formatted(slug, foreign))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail").value("Some of these monitors do not exist"));
		send(post(PATH), "{\"title\": \"Acme\", \"slug\": \"%s\", \"monitors\": [{\"id\": %d}, {\"id\": %d}]}"
			.formatted(slug, shop, shop)).andExpect(status().isBadRequest());

		send(post(PATH), "{\"title\": \"Acme\", \"slug\": \"%s\"}".formatted(slug)).andExpect(status().isCreated());
		send(post(PATH), "{\"title\": \"Acme\", \"slug\": \"%s\"}".formatted(slug)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.detail").value("this address is taken"));
	}

	@Test
	void hidesOtherUsersPages() throws Exception {
		long page = jdbc.sql("INSERT INTO status_pages (user_id, slug, title) VALUES (?, ?, 'Theirs') RETURNING id")
			.params(insertUser(), slug)
			.query(Long.class)
			.single();

		mvc.perform(get(PATH)).andExpect(jsonPath("$").isEmpty());
		mvc.perform(get(PATH + "/" + page)).andExpect(status().isNotFound());
		send(put(PATH + "/" + page), "{\"title\": \"Mine\", \"slug\": \"%s\"}".formatted(slug))
			.andExpect(status().isNotFound());
		mvc.perform(delete(PATH + "/" + page).with(xsrf())).andExpect(status().isNotFound());
	}

	private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
		return mvc.perform(request.with(xsrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private long insertUser() {
		return jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('bob@example.com', '!') RETURNING id")
			.query(Long.class)
			.single();
	}

	private long insertMonitor(long userId, String name) {
		return jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, ?, 'https://example.com') RETURNING id")
			.params(userId, name)
			.query(Long.class)
			.single();
	}

}
