package dev.nightjar.incident;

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
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
@Transactional
class IncidentNoteTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	CurrentUser currentUser;

	private long monitor;

	private long incident;

	@BeforeEach
	void createIncident() {
		monitor = insertMonitor(currentUser.id());
		incident = insertIncident(monitor);
	}

	@Test
	void writesAndDeletesNotesThroughTheApi() throws Exception {
		String note = write(monitor, incident, "Looking into it").andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		write(monitor, incident, "Found it").andExpect(status().isCreated());
		write(monitor, incident, " ").andExpect(status().isBadRequest());

		mvc.perform(get("/api/v1/monitors/{id}/incidents", monitor))
			.andExpect(jsonPath("$.incidents[0].notes", hasSize(2)))
			.andExpect(jsonPath("$.incidents[0].notes[0].text").value("Found it"));

		int id = JsonPath.read(note, "$.id");
		mvc.perform(delete("/api/v1/monitors/{id}/incidents/{incident}/notes/{note}", monitor, incident, id).with(xsrf()))
			.andExpect(status().isNoContent());
		mvc.perform(get("/api/v1/monitors/{id}/incidents", monitor))
			.andExpect(jsonPath("$.incidents[0].notes", hasSize(1)));
	}

	@Test
	void writesAndDeletesNotesOnThePage() throws Exception {
		String page = "/monitors/" + monitor + "/incidents/" + incident;
		mvc.perform(get("/monitors/{id}/incidents-panel", monitor))
			.andExpect(content().string(allOf(containsString(page), containsString("Write an update"))));
		mvc.perform(get(page))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Timeout"), containsString("Ongoing"))));

		mvc.perform(post(page + "/notes").with(xsrf()).param("text", "x".repeat(1_001)))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("x".repeat(1_001))));
		mvc.perform(post(page + "/notes").with(xsrf()).param("text", "Looking\r\ninto it"))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(containsString("Looking\ninto it"), not(containsString("<h1>")))));
		mvc.perform(get("/monitors/{id}/incidents-panel", monitor))
			.andExpect(content().string(containsString("Updates: 1")));

		long note = jdbc.sql("SELECT id FROM incident_notes").query(Long.class).single();
		mvc.perform(delete(page + "/notes/" + note).with(xsrf()))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(not(containsString("into it")), not(containsString("<textarea")))));
		// Once more, as from another tab that still shows it.
		mvc.perform(delete(page + "/notes/" + note).with(xsrf())).andExpect(status().isOk());
	}

	@Test
	void limitsNotesPerIncident() throws Exception {
		jdbc.sql("""
				INSERT INTO incident_notes (incident_id, text, created_at)
				SELECT ?, 'Still at it', now() FROM generate_series(1, 50)""").param(incident).update();

		write(monitor, incident, "One more").andExpect(status().isConflict());
		mvc.perform(post("/monitors/{id}/incidents/{incident}/notes", monitor, incident).with(xsrf())
			.param("text", "One more"))
			.andExpect(status().isConflict())
			.andExpect(content().string(allOf(containsString("the most allowed"), containsString(">One more</textarea>"))));
	}

	@Test
	void hidesOtherUsersIncidents() throws Exception {
		long foreign = insertMonitor(
				jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('bob@example.com', '!') RETURNING id")
					.query(Long.class)
					.single());
		long foreignIncident = insertIncident(foreign);

		write(foreign, foreignIncident, "Hi").andExpect(status().isNotFound());
		// Another's incident under one's own monitor.
		write(monitor, foreignIncident, "Hi").andExpect(status().isNotFound());
		mvc.perform(get("/monitors/{id}/incidents/{incident}", monitor, foreignIncident)).andExpect(status().isNotFound());
		mvc.perform(get("/monitors/{id}/incidents/{incident}", foreign, foreignIncident)).andExpect(status().isNotFound());
	}

	private ResultActions write(long monitorId, long incidentId, String text) throws Exception {
		return mvc.perform(post("/api/v1/monitors/{id}/incidents/{incident}/notes", monitorId, incidentId).with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"text\": \"" + text + "\"}"));
	}

	private long insertMonitor(long userId) {
		return jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Shop', 'https://example.com') RETURNING id")
			.param(userId)
			.query(Long.class)
			.single();
	}

	private long insertIncident(long monitorId) {
		return jdbc.sql("INSERT INTO incidents (monitor_id, started_at, cause) VALUES (?, now(), 'Timeout') RETURNING id")
			.param(monitorId)
			.query(Long.class)
			.single();
	}

}
