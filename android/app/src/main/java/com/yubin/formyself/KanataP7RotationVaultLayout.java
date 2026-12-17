package com.yubin.formyself;

/** Pure presence rules for the native QA rotation candidate; no storage authority. */
final class KanataP7RotationVaultLayout {
    static final int POPULATED_VERSION = 2;
    static final int ABSENT_VERSION = 3;
    static final int CATEGORY_ONLY_VERSION = 4;
    private static final int MAX_CANDIDATE_SLOT_CHARS = 60 * 1024;
    enum Layout { POPULATED, ABSENT, CATEGORY_ONLY, INVALID }
    private KanataP7RotationVaultLayout() {}

    static Layout persisted(boolean hasRecords, Object records, boolean hasCategories, Object categories) {
        if (!hasRecords && !hasCategories && records == null && categories == null) return Layout.ABSENT;
        if (!hasRecords && records == null && hasCategories && categories instanceof String only && !only.isEmpty()) {
            return Layout.CATEGORY_ONLY;
        }
        if (hasRecords && hasCategories && records instanceof String r && !r.isEmpty()
                && categories instanceof String c && !c.isEmpty()) return Layout.POPULATED;
        return Layout.INVALID;
    }

    static int candidateVersion(String records, String categories) {
        if (records == null && categories == null) return ABSENT_VERSION;
        if (records == null && categories != null && !categories.isEmpty()
                && categories.length() <= MAX_CANDIDATE_SLOT_CHARS) return CATEGORY_ONLY_VERSION;
        if (records == null || categories == null || records.isEmpty() || categories.isEmpty()
                || records.length() > MAX_CANDIDATE_SLOT_CHARS || categories.length() > MAX_CANDIDATE_SLOT_CHARS) return 0;
        return POPULATED_VERSION;
    }

    static boolean isSameLayout(Layout persisted, int candidateVersion) {
        return (persisted == Layout.POPULATED && candidateVersion == POPULATED_VERSION)
                || (persisted == Layout.ABSENT && candidateVersion == ABSENT_VERSION)
                || (persisted == Layout.CATEGORY_ONLY && candidateVersion == CATEGORY_ONLY_VERSION);
    }
}
