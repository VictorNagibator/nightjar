package dev.nightjar.engine;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * How checks travel between the web application and checker services: requests and
 * reports as JSON, keyed by the monitor's id, so that those of one monitor stay in order.
 */
public final class CheckMessages {

	/** Checks to run, from the web application to any checker. */
	public static final String REQUESTS = "nightjar.check-requests";

	/** Their results, from the checkers back to the web application. */
	public static final String REPORTS = "nightjar.check-reports";

	/** Fields that a newer version adds must not break an older reader. */
	private static final JsonMapper json = JsonMapper.builder()
		.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
		.build();

	private CheckMessages() {
	}

	public static String key(long monitorId) {
		return Long.toString(monitorId);
	}

	public static String write(CheckRequest request) {
		return json.writeValueAsString(request);
	}

	public static String write(CheckReport report) {
		return json.writeValueAsString(report);
	}

	/** @throws IllegalArgumentException if the message is not a valid request */
	public static CheckRequest readRequest(String message) {
		return read(message, CheckRequest.class);
	}

	/** @throws IllegalArgumentException if the message is not a valid report */
	public static CheckReport readReport(String message) {
		CheckReport report = read(message, CheckReport.class);
		if (report.request() == null || report.result() == null || report.result().checkedAt() == null) {
			throw new IllegalArgumentException("Incomplete report");
		}
		return report;
	}

	private static <T> T read(String message, Class<T> type) {
		try {
			return json.readValue(message, type);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("Not a valid " + type.getSimpleName(), ex);
		}
	}

}
