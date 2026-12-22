package dev.nightjar.checker;

import java.time.Instant;

import dev.nightjar.engine.CheckRequest;
import dev.nightjar.monitor.CheckMethod;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.web.AsciiUrl;

/** Translates between monitors and the check engine. */
final class Checks {

	private Checks() {
	}

	static CheckRequest request(CheckTarget target, Instant deadline) {
		return new CheckRequest(target.monitorId(), AsciiUrl.of(target.url()), target.method().name(), target.timeoutMs(),
				target.expectedStatus(), target.expectedText(), target.forbiddenText(), deadline);
	}

	static CheckTarget target(CheckRequest request) {
		return new CheckTarget(request.monitorId(), request.url(), CheckMethod.valueOf(request.method()),
				request.timeoutMs(), request.expectedStatus(), request.expectedText(), request.forbiddenText());
	}

}
