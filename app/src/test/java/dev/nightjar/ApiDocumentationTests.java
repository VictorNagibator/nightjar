package dev.nightjar;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.anEmptyMap;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The API description, which anyone may read without signing in. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ApiDocumentationTests {

	@Autowired
	MockMvc mvc;

	@Test
	void describesTheApiOnly() throws Exception {
		mvc.perform(get("/v3/api-docs"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.info.title").value("Nightjar API"))
			.andExpect(jsonPath("$.paths").value(not(anEmptyMap())))
			.andExpect(jsonPath("$.paths.keys()").value(everyItem(startsWith("/api/v1/"))))
			.andExpect(jsonPath("$.paths.keys()").value(hasItems("/api/v1/monitors", "/api/v1/auth/login",
					"/api/v1/auth/logout", "/api/v1/monitors/{id}/checks")));
	}

	@Test
	void describesSigningInAsAFormPost() throws Exception {
		mvc.perform(get("/v3/api-docs"))
			.andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.security").value(empty()))
			.andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.requestBody.content"
					+ "['application/x-www-form-urlencoded'].schema.required").value(hasItems("email", "password")))
			.andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.responses['204']").exists())
			.andExpect(jsonPath("$.paths['/api/v1/auth/register'].post.security").value(empty()))
			.andExpect(jsonPath("$.paths['/api/v1/monitors'].post.responses['201']").exists())
			.andExpect(jsonPath("$.paths['/api/v1/monitors'].post.responses['401']").exists())
			.andExpect(jsonPath("$.paths['/api/v1/monitors/{id}'].get.responses['404']").exists());
	}

	@Test
	void describesApiTokens() throws Exception {
		mvc.perform(get("/v3/api-docs"))
			.andExpect(jsonPath("$.components.securitySchemes.token.scheme").value("bearer"))
			.andExpect(jsonPath("$.security[*].token").exists())
			.andExpect(jsonPath("$.paths['/api/v1/auth/tokens'].post.security[0].session").exists())
			.andExpect(jsonPath("$.paths['/api/v1/auth/tokens'].post.security[*].token").isEmpty());
	}

	@Test
	void servesSwaggerUi() throws Exception {
		mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
	}

}
