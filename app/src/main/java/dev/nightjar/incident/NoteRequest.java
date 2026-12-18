package dev.nightjar.incident;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** @param text plain text; browsers post line breaks as two characters, kept as one */
record NoteRequest(@NotBlank @Size(max = IncidentNotes.MAX_LENGTH) String text) {

	NoteRequest {
		text = (text != null) ? text.replace("\r\n", "\n").strip() : null;
	}

}
