package org.studyeasy.hrassistant.memory;

/** One saved question and its answer. id is the id of the saved answer; intent says what kind of answer it was. */
public record Turn(long id, String question, String reply, String intent) {}
