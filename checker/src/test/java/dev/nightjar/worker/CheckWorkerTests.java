package dev.nightjar.worker;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.sun.net.httpserver.HttpServer;
import dev.nightjar.engine.CheckError;
import dev.nightjar.engine.CheckMessages;
import dev.nightjar.engine.CheckReport;
import dev.nightjar.engine.CheckRequest;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest
@Import(CheckWorkerTests.Containers.class)
class CheckWorkerTests {

	@Autowired
	KafkaTemplate<String, String> kafka;

	@Autowired
	ConsumerFactory<String, String> consumers;

	@Autowired
	MeterRegistry registry;

	private HttpServer server;

	private Consumer<String, String> reports;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
		server.createContext("/", (exchange) -> {
			exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/missing") ? 404 : 200, -1);
			exchange.close();
		});
		server.start();
		reports = consumers.createConsumer("test-" + UUID.randomUUID(), null);
		reports.subscribe(List.of(CheckMessages.REPORTS));
	}

	@AfterEach
	void stop() {
		reports.close();
		server.stop(0);
	}

	@Test
	void checksEachRequestAndReportsTheResult() {
		CheckRequest up = new CheckRequest(1, url("/"), "GET", 5_000, 200, Instant.now().plusSeconds(30));
		CheckRequest down = new CheckRequest(2, url("/missing"), "HEAD", 5_000, 200, Instant.now().plusSeconds(30));

		request(CheckMessages.write(up));
		request(CheckMessages.write(down));

		List<CheckReport> received = receive(2, up, down);
		assertThat(received).extracting(CheckReport::request).containsExactlyInAnyOrder(up, down);
		CheckReport upReport = received.stream().filter((report) -> report.request().equals(up)).findFirst().get();
		CheckReport downReport = received.stream().filter((report) -> report.request().equals(down)).findFirst().get();
		assertThat(upReport.result().success()).isTrue();
		assertThat(upReport.result().httpStatus()).isEqualTo(200);
		assertThat(downReport.result().success()).isFalse();
		assertThat(downReport.result().errorType()).isEqualTo(CheckError.UNEXPECTED_STATUS);
	}

	@Test
	void skipsExpiredAndUnreadableRequests() {
		double expired = registry.counter("nightjar.checks.expired").count();
		double invalid = registry.counter("nightjar.checks.requests.invalid").count();
		CheckRequest late = new CheckRequest(3, url("/"), "GET", 5_000, 200, Instant.now().minusSeconds(1));
		CheckRequest valid = new CheckRequest(4, url("/"), "GET", 5_000, 200);

		request(CheckMessages.write(late));
		request("{\"monitorId\":5,\"url\":\"http://127.0.0.1/\",\"method\":\"DELETE\"}");
		request(CheckMessages.write(valid));

		assertThat(receive(1, late, valid)).extracting(CheckReport::request).containsExactly(valid);
		await().untilAsserted(() -> {
			assertThat(registry.counter("nightjar.checks.expired").count()).isEqualTo(expired + 1);
			assertThat(registry.counter("nightjar.checks.requests.invalid").count()).isEqualTo(invalid + 1);
		});
	}

	private String url(String path) {
		return "http://127.0.0.1:" + server.getAddress().getPort() + path;
	}

	private void request(String message) {
		kafka.send(CheckMessages.REQUESTS, "1", message).join();
	}

	/**
	 * Waits for this many reports on the given requests, then a little longer for any that
	 * should not come. Ignores reports from other tests.
	 */
	private List<CheckReport> receive(int count, CheckRequest... requests) {
		List<CheckRequest> expected = List.of(requests);
		List<CheckReport> received = new ArrayList<>();
		long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
		while (received.size() < count && System.nanoTime() < until) {
			poll(received, expected, Duration.ofMillis(500));
		}
		poll(received, expected, Duration.ofSeconds(1));
		return received;
	}

	private void poll(List<CheckReport> received, List<CheckRequest> expected, Duration timeout) {
		for (ConsumerRecord<String, String> record : reports.poll(timeout)) {
			CheckReport report = CheckMessages.readReport(record.value());
			if (expected.contains(report.request())) {
				received.add(report);
			}
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Containers {

		@Bean
		@ServiceConnection
		KafkaContainer kafkaContainer() {
			return new KafkaContainer(DockerImageName.parse("apache/kafka-native:4.2.2"));
		}

	}

}
