package dev.nightjar.incident;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.nightjar.incident.Incident.Resolution;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * What owners write about their incidents for the visitors of status pages. An incident
 * without notes is never shown there.
 */
@Component
public class IncidentNotes {

	static final int MAX_LENGTH = 1_000;

	static final int MAX_PER_INCIDENT = 50;

	private final JdbcClient jdbc;

	private final Clock clock;

	IncidentNotes(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * The incidents of these monitors that have notes and are open or ended after the
	 * given time, newest first. The caller decides who may see them.
	 */
	@Transactional(readOnly = true)
	public List<Published> published(Collection<Long> monitorIds, Instant endedAfter) {
		if (monitorIds.isEmpty()) {
			return List.of();
		}
		Map<Long, Published> found = new LinkedHashMap<>();
		jdbc.sql("""
				SELECT i.id, i.monitor_id, i.started_at, i.resolved_at, i.resolution FROM incidents i
				WHERE i.monitor_id IN (:monitors) AND (i.resolved_at IS NULL OR i.resolved_at > :after)
				    AND EXISTS (SELECT 1 FROM incident_notes n WHERE n.incident_id = i.id)
				ORDER BY i.started_at DESC, i.id DESC
				""").param("monitors", monitorIds).param("after", utc(endedAfter)).query((rs) -> {
			found.put(rs.getLong("id"), new Published(rs.getLong("monitor_id"), instant(rs, "started_at"),
					instant(rs, "resolved_at"), Resolution.CANCELLED.name().equals(rs.getString("resolution")), List.of()));
		});
		Map<Long, List<Note>> notes = find(found.keySet());
		return found.entrySet()
			.stream()
			.map((entry) -> entry.getValue().with(notes.getOrDefault(entry.getKey(), List.of())))
			.toList();
	}

	/** The notes on each of these incidents, newest first; those without any are left out. */
	@Transactional(readOnly = true)
	Map<Long, List<Note>> find(Collection<Long> incidentIds) {
		if (incidentIds.isEmpty()) {
			return Map.of();
		}
		record Row(long incidentId, Note note) {
		}
		return jdbc
			.sql("SELECT id, incident_id, text, created_at FROM incident_notes WHERE incident_id IN (:ids) ORDER BY id DESC")
			.param("ids", incidentIds)
			.query((rs, _) -> new Row(rs.getLong("incident_id"),
					new Note(rs.getLong("id"), rs.getString("text"), instant(rs, "created_at"))))
			.list()
			.stream()
			.collect(Collectors.groupingBy(Row::incidentId, Collectors.mapping(Row::note, Collectors.toList())));
	}

	/**
	 * Responds with 404 unless the incident is the monitor's, and with 409 if it has as
	 * many notes as allowed.
	 */
	@Transactional
	Note add(long monitorId, long incidentId, String text) {
		// The lock keeps parallel requests from all seeing room for one more.
		jdbc.sql("SELECT id FROM incidents WHERE id = ? AND monitor_id = ? FOR NO KEY UPDATE")
			.params(incidentId, monitorId)
			.query(Long.class)
			.optional()
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
		int count = jdbc.sql("SELECT count(*) FROM incident_notes WHERE incident_id = ?")
			.param(incidentId)
			.query(Integer.class)
			.single();
		if (count >= MAX_PER_INCIDENT) {
			throw new ErrorResponseException(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
					"This incident already has %d updates, the most allowed".formatted(MAX_PER_INCIDENT)), null);
		}
		Instant now = clock.instant();
		long id = jdbc.sql("INSERT INTO incident_notes (incident_id, text, created_at) VALUES (?, ?, ?) RETURNING id")
			.params(incidentId, text, utc(now))
			.query(Long.class)
			.single();
		return new Note(id, text, now);
	}

	/** Responds with 404 unless the note is on that incident of the monitor. */
	@Transactional
	void delete(long monitorId, long incidentId, long noteId) {
		int deleted = jdbc.sql("""
				DELETE FROM incident_notes n USING incidents i
				WHERE n.id = ? AND n.incident_id = ? AND i.id = n.incident_id AND i.monitor_id = ?
				""").params(noteId, incidentId, monitorId).update();
		if (deleted == 0) {
			throw new ErrorResponseException(HttpStatus.NOT_FOUND);
		}
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime time = rs.getObject(column, OffsetDateTime.class);
		return (time != null) ? time.toInstant() : null;
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	public record Note(long id, String text, Instant createdAt) {
	}

	/**
	 * An incident as visitors may see it, without its cause.
	 * @param resolvedAt null while it is open
	 * @param cancelled whether it ended by a change to the monitor, which says nothing
	 * about whether the service is back
	 * @param notes newest first
	 */
	public record Published(long monitorId, Instant startedAt, Instant resolvedAt, boolean cancelled,
			List<Note> notes) {

		private Published with(List<Note> notes) {
			return new Published(monitorId, startedAt, resolvedAt, cancelled, notes);
		}

	}

}
