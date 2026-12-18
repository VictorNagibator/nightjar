package dev.nightjar.monitor;

import java.time.Clock;

import dev.nightjar.user.AccountDeletion;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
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
		monitor.update(monitor.settings().withEnabled(enabled), clock.instant()).ifPresent(events::publishEvent);
		return monitor;
	}

	@Transactional
	void delete(long userId, long id) {
		monitors.delete(findForUpdate(userId, id));
	}

	/**
	 * Waits for checks being recorded. They lock a monitor first and then, when they write
	 * an alert, its owner; deleting the owner first would lock the other way round and
	 * deadlock. The owner's lock keeps new monitors out, but does not block alerts.
	 */
	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void on(AccountDeletion deletion) {
		monitors.lockOwner(deletion.userId());
		monitors.lockOwned(deletion.userId());
	}

	private Monitor findForUpdate(long userId, long id) {
		return monitors.findForUpdate(id, userId).orElseThrow(() -> new MonitorNotFoundException(id));
	}

}
