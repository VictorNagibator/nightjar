package dev.nightjar;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;

import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real servers: actuator has its own port, which MockMvc does not reach. That port must
 * be a number: with both set to 0, Spring Boot takes them for the same port. Tests
 * export no metrics unless asked to.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "nightjar.checker.enabled=false")
@AutoConfigureMetrics
@Import(TestcontainersConfiguration.class)
class MetricsTests {

	@DynamicPropertySource
	static void managementPort(DynamicPropertyRegistry registry) throws IOException {
		try (ServerSocket socket = new ServerSocket(0)) {
			int free = socket.getLocalPort();
			registry.add("management.server.port", () -> free);
		}
	}

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	int port;

	@LocalManagementPort
	int managementPort;

	@Test
	void servesMetricsOnTheManagementPortOnly() throws Exception {
		HttpResponse<String> metrics = get(managementPort, "/actuator/prometheus");
		assertThat(metrics.statusCode()).isEqualTo(200);
		assertThat(metrics.body()).contains("nightjar_checks_capacity{application=\"nightjar\"}",
				"nightjar_monitors{application=\"nightjar\",status=\"down\"}", "nightjar_incidents_open",
				"nightjar_notifications_pending", "jvm_memory_used_bytes");

		HttpResponse<String> outside = get(port, "/actuator/prometheus");
		assertThat(outside.statusCode()).isNotEqualTo(200);
		assertThat(outside.body()).doesNotContain("nightjar_checks");
	}

	@Test
	void answersProbesOnTheMainPort() throws Exception {
		assertThat(get(port, "/livez").statusCode()).isEqualTo(200);
		assertThat(get(port, "/readyz").statusCode()).isEqualTo(200);
		assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200);
	}

	private HttpResponse<String> get(int port, String path) throws IOException, InterruptedException {
		return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
				HttpResponse.BodyHandlers.ofString());
	}

}
