package org.studyeasy.hrassistant.policy;

import java.util.List;
import org.studyeasy.hrassistant.auth.CurrentUser;

/** The policy search as one signed-in user. The tests put a fake behind this. */
public interface PolicySearcher {

    /** One rule found for one question, with its reranker score. */
    record Hit(long id, java.util.UUID documentId, String docKey, String document, String version, String section,
               String title, String path, String text, Integer page, boolean suspicious, List<String> offices,
               double score) {}

    /** The rules found, and the facts Horilla gave about the asker. */
    record Found(List<Hit> hits, Reader reader) {

        /** Nothing found, and Horilla's office is one the documents do not cover. */
        public boolean officeNotCovered() {
            return hits.isEmpty() && reader.office() != null && !PolicyText.OFFICES.contains(reader.office());
        }
    }

    /** The index or a search model could not be used. */
    class Unavailable extends RuntimeException {
        public Unavailable() {
            super("policy search unavailable");
        }
    }

    Found search(CurrentUser user, String query);

    /** Loads the models now, so the first question does not wait for them. */
    default void load() {}

}
