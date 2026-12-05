package dev.nightjar.checker;

import dev.nightjar.engine.CheckMessages;
import dev.nightjar.engine.CheckReport;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.kafka.annotation.KafkaListener;

/**
 * Stores the results that checkers report. Kafka may deliver a report twice, after a
 * rebalance or a crash; {@link CheckHistory} stores it once.
 */
class CheckReportListener {

	private static final Logger log = LoggerFactory.getLogger(CheckReportListener.class);

	private final CheckHistory history;

	private final Counter invalid;

	CheckReportListener(CheckHistory history, MeterRegistry registry) {
		this.history = history;
		this.invalid = Counter.builder("nightjar.checks.reports.invalid")
			.description("Check reports that could not be read and were skipped")
			.register(registry);
	}

	@KafkaListener(id = "check-reports", topics = CheckMessages.REPORTS, groupId = "nightjar")
	void receive(String message) {
		CheckReport report;
		try {
			report = CheckMessages.readReport(message);
		}
		catch (IllegalArgumentException ex) {
			// Retrying would not help, and would hold up the reports behind it.
			log.warn("Skipping a check report that cannot be read", ex);
			invalid.increment();
			return;
		}
		history.record(Checks.target(report.request()), report.result());
	}

}
