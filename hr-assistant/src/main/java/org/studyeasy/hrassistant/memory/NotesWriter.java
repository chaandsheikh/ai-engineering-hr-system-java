package org.studyeasy.hrassistant.memory;

import java.util.List;
import java.util.Optional;

/** Whoever proposes the notes for a chat. Claude does; the proposal is only a proposal ({@link NotesRules}). */
public interface NotesWriter {

    /** Nothing when there is no proposal: Claude is off, failed, or did not call save_notes. */
    Optional<NotesRules.Proposal> propose(State notes, List<Turn> newTurns, int employeeId);
}
