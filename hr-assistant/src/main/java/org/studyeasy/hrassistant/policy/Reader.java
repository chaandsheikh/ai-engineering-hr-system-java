package org.studyeasy.hrassistant.policy;

/**
 * The facts that decide which documents a person may read: company, office, contract type, HR or not.
 * Always Horilla's answer. A null means Horilla did not say, and the SQL then shows nothing that depends on it.
 */
public record Reader(Integer companyId, String companyName, String office, String contract, boolean hr) {

    public Reader() {
        this(null, "", null, null, false);
    }

    public Reader withHr(boolean isHr) {
        return new Reader(companyId, companyName, office, contract, isHr);
    }
}
