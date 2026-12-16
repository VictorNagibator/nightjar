package dev.nightjar.engine;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CheckMessagesTests {

	private static final Instant NOW = Instant.parse("2026-12-05T12:00:00.123Z");

	@Test
	void requestsSurviveTheTrip() {
		CheckRequest request = new CheckRequest(7, "https://example.com/health", "HEAD", 5_000, 204, NOW);

		assertThat(CheckMessages.readRequest(CheckMessages.write(request))).isEqualTo(request);
	}

	@Test
	void requestsKeepTheirTexts() {
		CheckRequest request = new CheckRequest(7, "https://example.com", "GET", 5_000, 200, "Welcome", "Error",
				NOW);

		assertThat(CheckMessages.readRequest(CheckMessages.write(request))).isEqualTo(request);
	}

	@Test
	void reportsSurviveTheTrip() {
		CheckRequest request = new CheckRequest(7, "https://example.com", "GET", 5_000, 200);
		CheckReport success = new CheckReport(request, CheckResult.response(NOW, 200, 42, true,
				new CertificateExpiry("example.com", Instant.parse("2027-02-01T23:59:59Z"))));
		CheckReport failure = new CheckReport(request, CheckResult.failure(NOW, CheckError.DNS));

		assertThat(CheckMessages.readReport(CheckMessages.write(success))).isEqualTo(success);
		assertThat(CheckMessages.readReport(CheckMessages.write(failure))).isEqualTo(failure);
	}

	@Test
	void readsReportsOfCheckersThatDoNotKnowCertificates() {
		CheckReport report = CheckMessages.readReport("""
				{"request":{"monitorId":7,"url":"https://example.com","method":"GET","timeoutMs":5000,
				 "expectedStatus":200},
				 "result":{"checkedAt":"2026-12-05T12:00:00.123Z","success":true,"httpStatus":200,"latencyMs":42}}""");

		assertThat(report.result().success()).isTrue();
		assertThat(report.result().certificate()).isNull();
	}

	@Test
	void datesAreReadableText() {
		String message = CheckMessages.write(new CheckRequest(7, "https://example.com", "GET", 5_000, 200, NOW));

		assertThat(message).contains("\"deadline\":\"2026-12-05T12:00:00.123Z\"");
	}

	@Test
	void ignoresFieldsAddedLater() {
		CheckRequest request = CheckMessages.readRequest("""
				{"monitorId":7,"url":"https://example.com","method":"GET","timeoutMs":5000,
				 "expectedStatus":200,"region":"eu"}""");

		assertThat(request.monitorId()).isEqualTo(7);
		assertThat(request.deadline()).isNull();
	}

	@Test
	void refusesInvalidMessages() {
		assertThatIllegalArgumentException().isThrownBy(() -> CheckMessages.readRequest("not json"));
		assertThatIllegalArgumentException().isThrownBy(() -> CheckMessages.readRequest("""
				{"monitorId":7,"url":"https://example.com","method":"POST","timeoutMs":5000,"expectedStatus":200}"""));
		assertThatIllegalArgumentException().isThrownBy(() -> CheckMessages.readRequest("""
				{"monitorId":7,"url":"https://example.com","method":"GET","timeoutMs":600000,"expectedStatus":200}"""));
		assertThatIllegalArgumentException().isThrownBy(() -> CheckMessages.readRequest("""
				{"monitorId":7,"url":"https://example.com","method":"HEAD","timeoutMs":5000,"expectedStatus":200,
				 "expectedText":"Welcome"}"""));
		assertThatIllegalArgumentException().isThrownBy(() -> CheckMessages.readReport("{\"request\":null}"));
	}

}
