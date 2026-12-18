package dev.nightjar.incident;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import dev.nightjar.incident.Incident.Resolution;
import dev.nightjar.monitor.MonitorEvent;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Keeps incidents in step with monitors, in the very transaction that changes them. */
@Component
class Incidents {

	private static final String COLUMNS = "id, started_at, resolved_at, resolution, cause";

	private final JdbcClient jdbc;

	private final ApplicationEventPublisher events;

	Incidents(JdbcClient jdbc, ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.events = events;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void on(MonitorEvent event) {
		switch (event) {
			case MonitorEvent.WentDown down -> {
				long id = open(down);
				events.publishEvent(new IncidentEvent.Opened(id, down.monitor(), down.since(), down.cause()));
			}
			case MonitorEvent.Recovered recovered ->
				resolve(recovered.monitor().id(), recovered.at(), Resolution.RECOVERED)
					.ifPresent(incident -> events.publishEvent(new IncidentEvent.Recovered(incident.id(),
							recovered.monitor(), incident.startedAt(), incident.resolvedAt())));
			case MonitorEvent.Restarted restarted ->
				resolve(restarted.monitor().id(), restarted.at(), Resolution.CANCELLED);
			case MonitorEvent.CertificateExpiring _ -> {
				// A warning, not an outage.
			}
		}
	}

	/** Newest first, with ids strictly below {@code before}. */
	@Transactional(readOnly = true)
	public List<Incident> find(long monitorId, long before, int limit) {
		return jdbc
			.sql("SELECT " + COLUMNS + " FROM incidents WHERE monitor_id = ? AND id < ? ORDER BY id DESC LIMIT ?")
			.params(monitorId, before, limit)
			.query(Incidents::map)
			.list();
	}

	@Transactional(readOnly = true)
	public Optional<Incident> find(long monitorId, long id) {
		return jdbc.sql("SELECT " + COLUMNS + " FROM incidents WHERE monitor_id = ? AND id = ?")
			.params(monitorId, id)
			.query(Incidents::map)
			.optional();
	}

	private long open(MonitorEvent.WentDown down) {
		return jdbc.sql("INSERT INTO incidents (monitor_id, started_at, cause) VALUES (?, ?, ?) RETURNING id")
			.params(down.monitor().id(), utc(down.since()), down.cause())
			.query(Long.class)
			.single();
	}

	private Optional<Incident> resolve(long monitorId, Instant at, Resolution resolution) {
		// GREATEST: the clocks of two instances may disagree slightly.
		return jdbc.sql("""
				UPDATE incidents SET resolved_at = GREATEST(started_at, ?), resolution = ?
				WHERE monitor_id = ? AND resolved_at IS NULL
				RETURNING\s""" + COLUMNS).params(utc(at), resolution.name(), monitorId).query(Incidents::map).optional();
	}

	private static Incident map(ResultSet rs, int rowNumber) throws SQLException {
		OffsetDateTime resolvedAt = rs.getObject("resolved_at", OffsetDateTime.class);
		String resolution = rs.getString("resolution");
		return new Incident(rs.getLong("id"), rs.getObject("started_at", OffsetDateTime.class).toInstant(),
				resolvedAt != null ? resolvedAt.toInstant() : null,
				resolution != null ? Resolution.valueOf(resolution) : null, rs.getString("cause"));
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}
