package com.yubin.formyself;

/**
 * Package-private activation policy isolating M2/M6 QA gate semantics from P7 synthetic identity.
 *
 * <p>P7 synthetic identity is recognized ONLY when:
 * {@code BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC
 * && "com.yubin.formyself.p7qa".equals(packageName)}.
 *
 * <p>Native SQLite plugin dispatch is enabled ONLY for exact M2/M6 QA builds or exact isolated
 * debug {@code .p7qa} builds. In P7, bridge dispatch still cannot acquire an ordinary-operation
 * lease unless {@link #evaluateP7Admission} proves an initialized, non-blocked, {@code READY},
 * {@code FINALIZED} authoritative generation exists and passes on-disk route checks without
 * falling back to {@code no_backup/kanata-sqlite-v1} or creating generations.
 */
final class KanataSqliteActivationPolicy {
    static final String M2_PACKAGE_NAME = "com.yubin.formyself.m2qa";
    static final String P7_PACKAGE_NAME = "com.yubin.formyself.p7qa";

    private KanataSqliteActivationPolicy() {}

    /**
     * Preserves exact legacy M2/M6 synthetic gate semantics untouched.
     */
    static boolean isM2Activated(boolean m2Synthetic, String packageName) {
        return m2Synthetic && M2_PACKAGE_NAME.equals(packageName);
    }

    /**
     * Exact P7 synthetic build-and-package identity predicate.
     * Rejects release builds, conflicting M2+P7 flags, ordinary APKs, and any non-exact package name.
     */
    static boolean isP7SyntheticIdentityAllowed(
            boolean debugBuild,
            boolean p7Synthetic,
            boolean m2Synthetic,
            String packageName) {
        return debugBuild
                && p7Synthetic
                && !m2Synthetic
                && P7_PACKAGE_NAME.equals(packageName);
    }

    /**
     * Determines whether {@link KanataSqlitePlugin} bridge dispatch is eligible to execute.
     * Allowed ONLY for exact legacy M2/M6 QA builds or exact isolated debug {@code .p7qa} builds.
     * Ordinary APKs, release builds, conflicting flags, and non-exact packages always return {@code false}.
     * For P7, returning {@code true} only enters {@code AdmissionManager}, which stays closed until
     * {@link #evaluateP7Admission} proves a verified authoritative generation on disk.
     */
    static boolean isSqliteBridgeDispatchActivated(
            boolean debugBuild,
            boolean p7Synthetic,
            boolean m2Synthetic,
            String packageName) {
        return isP7SyntheticIdentityAllowed(debugBuild, p7Synthetic, m2Synthetic, packageName)
                || isM2Activated(m2Synthetic, packageName);
    }

    /**
     * Reports P7 native capability identity ONLY when exact P7 identity, native {@code KanataSqlite}
     * plugin registration on the Capacitor bridge, and the SQLCipher native class are all observed.
     * Does not claim that an authoritative generation is ready or that bridge admission is open.
     */
    static boolean isP7CapabilityIdentityObserved(
            boolean p7IdentityAllowed,
            boolean sqlitePluginRegistered,
            boolean sqlcipherNativeAvailable) {
        return p7IdentityAllowed && sqlitePluginRegistered && sqlcipherNativeAvailable;
    }

    /**
     * Reports P7 authoritative bridge activation ONLY when capability identity is observed AND
     * authoritative admission/generation readiness on disk is verified (never from flags alone).
     */
    static boolean isP7BridgeActivated(
            boolean p7IdentityAllowed,
            boolean sqlitePluginRegistered,
            boolean sqlcipherNativeAvailable,
            boolean p7AuthoritativeAdmissionReady) {
        return isP7CapabilityIdentityObserved(
                p7IdentityAllowed, sqlitePluginRegistered, sqlcipherNativeAvailable)
                && p7AuthoritativeAdmissionReady;
    }

    static final class AdmissionDecision {
        final boolean open;
        final String reasonCode;

        private AdmissionDecision(boolean open, String reasonCode) {
            this.open = open;
            this.reasonCode = reasonCode;
        }

        static AdmissionDecision allow() {
            return new AdmissionDecision(true, "READY");
        }

        static AdmissionDecision refuse(String reasonCode) {
            return new AdmissionDecision(false, reasonCode);
        }
    }

    /**
     * Fail-closed P7 ordinary-operation admission evaluator.
     * Refuses uninitialized, blocked, non-READY, non-FINALIZED, pending-cleanup, empty/blank
     * generation, generation mismatch, unverified/unsafe/missing on-disk files, legacy/recovery
     * state, or invalid package/flags.
     */
    static AdmissionDecision evaluateP7Admission(
            boolean p7IdentityAllowed,
            boolean installationPackageMatches,
            boolean initialized,
            boolean blocked,
            String recoveryAction,
            boolean hasHeadRecord,
            String headState,
            String cleanupStatus,
            boolean hasPendingCleanupParticipants,
            String activeGenerationId,
            String expectedActiveGenerationId,
            boolean activeGenerationRouteVerifiedOnDisk,
            boolean legacyAndRecoveryClean) {
        if (!p7IdentityAllowed) {
            return AdmissionDecision.refuse("P7_IDENTITY_INVALID");
        }
        if (!legacyAndRecoveryClean) {
            return AdmissionDecision.refuse("LEGACY_OR_RECOVERY_PRESENT");
        }
        if (blocked) {
            return AdmissionDecision.refuse("TX_CONTROL_BLOCKED");
        }
        if (!initialized) {
            return AdmissionDecision.refuse("TX_CONTROL_UNINITIALIZED");
        }
        if (!installationPackageMatches) {
            return AdmissionDecision.refuse("P7_IDENTITY_INVALID");
        }
        if (!"READY".equals(recoveryAction)) {
            return AdmissionDecision.refuse("RECOVERY_ACTION_NOT_READY");
        }
        if (!hasHeadRecord || !"FINALIZED".equals(headState)) {
            return AdmissionDecision.refuse("HEAD_NOT_FINALIZED");
        }
        if (hasPendingCleanupParticipants
                || (!"NONE".equals(cleanupStatus) && !"COMPLETE".equals(cleanupStatus))) {
            return AdmissionDecision.refuse("ROTATION_CLEANUP_PENDING");
        }
        if (activeGenerationId == null
                || activeGenerationId.isEmpty()
                || !activeGenerationId.equals(activeGenerationId.trim())) {
            return AdmissionDecision.refuse("EMPTY_OR_INVALID_GENERATION");
        }
        if (expectedActiveGenerationId != null && !expectedActiveGenerationId.equals(activeGenerationId)) {
            return AdmissionDecision.refuse("ACTIVE_GENERATION_MISMATCH");
        }
        if (!activeGenerationRouteVerifiedOnDisk) {
            return AdmissionDecision.refuse("GENERATION_ROUTE_UNVERIFIED");
        }
        return AdmissionDecision.allow();
    }

    enum StorageTargetKind {
        AUTHORITATIVE,
        FALLBACK,
        REFUSE
    }

    static final class StorageTargetDecision {
        final StorageTargetKind kind;
        final String refusalCode;

        private StorageTargetDecision(StorageTargetKind kind, String refusalCode) {
            this.kind = kind;
            this.refusalCode = refusalCode;
        }

        static StorageTargetDecision authoritative() {
            return new StorageTargetDecision(StorageTargetKind.AUTHORITATIVE, "");
        }

        static StorageTargetDecision fallback() {
            return new StorageTargetDecision(StorageTargetKind.FALLBACK, "");
        }

        static StorageTargetDecision refuse(String refusalCode) {
            return new StorageTargetDecision(StorageTargetKind.REFUSE, refusalCode);
        }
    }

    /**
     * Pure storage-target resolution policy for {@link KanataSqlitePlugin}.
     *
     * <p>For P7 exact isolated identity:
     * explicitly rejects any non-authoritative fallback, requires initialized, non-blocked,
     * {@code READY}, {@code FINALIZED} control state with non-empty {@code activeGenerationId}
     * and on-disk generation route verification, and rejects {@code create} against an existing
     * finalized generation.
     *
     * <p>For M2 and all other identities, preserves legacy target-resolution behavior unchanged.
     */
    static StorageTargetDecision evaluateStorageTarget(
            boolean p7ExactIdentity,
            boolean create,
            boolean initialized,
            boolean blocked,
            String recoveryAction,
            boolean hasHeadRecord,
            String headState,
            String activeGenerationId,
            boolean activeGenerationRouteVerifiedOnDisk) {
        if (!p7ExactIdentity) {
            if (blocked) {
                return StorageTargetDecision.refuse("STATE_UNKNOWN");
            }
            if (initialized && hasHeadRecord && activeGenerationId != null && !activeGenerationId.isEmpty()) {
                if (create) {
                    return StorageTargetDecision.refuse("INCOMPLETE_CREATION");
                }
                return StorageTargetDecision.authoritative();
            }
            return StorageTargetDecision.fallback();
        }

        if (blocked) {
            return StorageTargetDecision.refuse("STATE_UNKNOWN");
        }
        if (!initialized) {
            return StorageTargetDecision.refuse(create ? "STATE_UNKNOWN" : "DATABASE_ABSENT");
        }
        if (!hasHeadRecord || !"READY".equals(recoveryAction) || !"FINALIZED".equals(headState)) {
            return StorageTargetDecision.refuse("STATE_UNKNOWN");
        }
        if (activeGenerationId == null || activeGenerationId.trim().isEmpty()) {
            return StorageTargetDecision.refuse(create ? "STATE_UNKNOWN" : "DATABASE_ABSENT");
        }
        if (!activeGenerationRouteVerifiedOnDisk) {
            return StorageTargetDecision.refuse("STATE_UNKNOWN");
        }
        if (create) {
            return StorageTargetDecision.refuse("INCOMPLETE_CREATION");
        }
        return StorageTargetDecision.authoritative();
    }
}
