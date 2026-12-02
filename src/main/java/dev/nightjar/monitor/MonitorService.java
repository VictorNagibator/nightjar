package dev.nightjar.monitor;

import java.time.Clock;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MonitorService {

	private final MonitorRepository monitors;

	private final Clock clock;

	MonitorService(MonitorRepository monitors, Clock clock) {
		this.monitors = monitors;
		this.clock = clock;
	}

	@Transactional
	Monitor create(long userId, MonitorSettings settings) {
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
		monitor.update(settings, clock.instant());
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
