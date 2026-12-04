package dev.nightjar.monitor;

import java.time.Clock;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MonitorService {

	private final MonitorRepository monitors;

	private final Clock clock;

	private final ApplicationEventPublisher events;

	private final MonitorProperties properties;

	MonitorService(MonitorRepository monitors, Clock clock, ApplicationEventPublisher events,
			MonitorProperties properties) {
		this.monitors = monitors;
		this.clock = clock;
		this.events = events;
		this.properties = properties;
	}

	@Transactional
	Monitor create(long userId, MonitorSettings settings) {
		// Without the lock, parallel requests could all see room for one more.
		monitors.lockOwner(userId);
		if (monitors.countByUserId(userId) >= properties.maxPerUser()) {
			throw new MonitorLimitExceededException(properties.maxPerUser());
		}
		return monitors.save(new Monitor(userId, settings, clock.instant()));
	}

	@Transactional(readOnly = true)
	Page<Monitor> list(long userId, int page, int size) {
		return monitors.findByUserId(userId, PageRequest.of(page, size, Sort.by("id").descending()));
	}

	@Transactional(readOnly = true)
	Monitor get(long userId, long id) {
		return monitors.findByIdAndUserId(id, userId).orElseThrow(() -> new MonitorNotFoundException(id));
	}

	@Transactional
	Monitor update(long userId, long id, MonitorSettings settings) {
		Monitor monitor = findForUpdate(userId, id);
		monitor.update(settings, clock.instant()).ifPresent(events::publishEvent);
		return monitor;
	}

	/** Pauses or resumes the monitor, keeping its other settings. */
	@Transactional
	Monitor setEnabled(long userId, long id, boolean enabled) {
		Monitor monitor = findForUpdate(userId, id);
		MonitorSettings settings = new MonitorSettings(monitor.getName(), monitor.getUrl(), monitor.getMethod(),
				monitor.getIntervalSec(), monitor.getTimeoutMs(), monitor.getExpectedStatus(), enabled);
		monitor.update(settings, clock.instant()).ifPresent(events::publishEvent);
		return monitor;
	}

	@Transactional
	void delete(long userId, long id) {
		monitors.delete(findForUpdate(userId, id));
	}

	private Monitor findForUpdate(long userId, long id) {
		return monitors.findForUpdate(id, userId).orElseThrow(() -> new MonitorNotFoundException(id));
	}

}
