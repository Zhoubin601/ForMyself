package com.yubin.formyself;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure local JVM unit tests covering flag and package-name combinations for
 * {@link KanataSqliteActivationPolicy}.
 *
 * <p>Note: Pure JVM unit tests do not instantiate {@code MainActivity} or Capacitor's
 * {@code Bridge}; actual runtime plugin registration ({@code bridge.getPlugin("KanataSqlite") != null})
 * and native SQLCipher library loading must still be verified on Android/instrumentation.
 */
public final class KanataSqliteActivationPolicyTest {
    private static final String ORDINARY_PACKAGE = "com.yubin.formyself";
    private static final String M2_PACKAGE = "com.yubin.formyself.m2qa";
    private static final String P7_PACKAGE = "com.yubin.formyself.p7qa";

    @Test
    public void p7IdentityAllowedOnlyForExactDebugP7BuildWithoutM2() {
        assertTrue(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, P7_PACKAGE));

        // Ordinary debug and release APKs must remain disabled.
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, false, false, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(false, false, false, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, false, false, P7_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(false, true, false, P7_PACKAGE));

        // Conflicting M2 + P7 flags must always fail P7 identity.
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, true, P7_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, true, M2_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, true, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(false, true, true, P7_PACKAGE));

        // False or non-exact package identities must fail.
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, null));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, ""));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, M2_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, P7_PACKAGE + ".shadow"));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, P7_PACKAGE + " "));
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(true, true, false, "COM.YUBIN.FORMYSELF.P7QA"));
    }

    @Test
    public void m2GateSemanticsRemainPreservedAndOrdinaryApkDisabled() {
        assertTrue(KanataSqliteActivationPolicy.isM2Activated(true, M2_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isM2Activated(true, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isM2Activated(true, P7_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isM2Activated(true, null));
        assertFalse(KanataSqliteActivationPolicy.isM2Activated(false, M2_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isM2Activated(false, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isM2Activated(false, P7_PACKAGE));
    }

    @Test
    public void bridgeDispatchEligibleOnlyForExactP7AndM2WhileOrdinaryApkRemainsClosed() {
        assertTrue(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(true, true, false, P7_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(false, true, false, P7_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(true, false, false, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(false, false, false, ORDINARY_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(true, true, true, P7_PACKAGE));
        assertFalse(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(true, true, false, P7_PACKAGE + ".shadow"));

        // Legacy M2 gate stays intact.
        assertTrue(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(true, false, true, M2_PACKAGE));
    }

    @Test
    public void p7CapabilityIdentityAndActivatedRequireRealAuthoritativeReadiness() {
        assertTrue(KanataSqliteActivationPolicy.isP7CapabilityIdentityObserved(true, true, true));
        assertTrue(KanataSqliteActivationPolicy.isP7BridgeActivated(true, true, true, true));

        // Flags + registered + native class alone must NOT report P7 bridge activated without authoritative readiness.
        assertFalse(KanataSqliteActivationPolicy.isP7BridgeActivated(true, true, true, false));

        // Missing native registered KanataSqlite instance, missing identity, or missing SQLCipher class.
        assertFalse(KanataSqliteActivationPolicy.isP7CapabilityIdentityObserved(true, false, true));
        assertFalse(KanataSqliteActivationPolicy.isP7CapabilityIdentityObserved(true, true, false));
        assertFalse(KanataSqliteActivationPolicy.isP7CapabilityIdentityObserved(false, true, true));
        assertFalse(KanataSqliteActivationPolicy.isP7CapabilityIdentityObserved(false, false, false));

        assertFalse(KanataSqliteActivationPolicy.isP7BridgeActivated(true, false, true, true));
        assertFalse(KanataSqliteActivationPolicy.isP7BridgeActivated(true, true, false, true));
        assertFalse(KanataSqliteActivationPolicy.isP7BridgeActivated(false, true, true, true));
    }

    @Test
    public void activeBuildConfigMatchesPolicyInvariants() {
        boolean expectedP7Identity = BuildConfig.DEBUG
                && BuildConfig.KANATA_P7_SYNTHETIC
                && !BuildConfig.KANATA_M2_SYNTHETIC
                && P7_PACKAGE.equals(BuildConfig.APPLICATION_ID);
        assertEquals(
                expectedP7Identity,
                KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                        BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC,
                        BuildConfig.KANATA_M2_SYNTHETIC,
                        BuildConfig.APPLICATION_ID));

        boolean expectedM2 = BuildConfig.KANATA_M2_SYNTHETIC
                && M2_PACKAGE.equals(BuildConfig.APPLICATION_ID);
        assertEquals(
                expectedP7Identity || expectedM2,
                KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(
                        BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC,
                        BuildConfig.KANATA_M2_SYNTHETIC,
                        BuildConfig.APPLICATION_ID));

        if (!BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC) {
            assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                    BuildConfig.DEBUG,
                    BuildConfig.KANATA_P7_SYNTHETIC,
                    BuildConfig.KANATA_M2_SYNTHETIC,
                    BuildConfig.APPLICATION_ID));
            assertFalse(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(
                    BuildConfig.DEBUG,
                    BuildConfig.KANATA_P7_SYNTHETIC,
                    BuildConfig.KANATA_M2_SYNTHETIC,
                    BuildConfig.APPLICATION_ID));
        }
    }

    @Test
    public void p7AdmissionOpensOnlyForVerifiedAuthoritativeFinalizedGeneration() {
        for (String cleanup : new String[] { "NONE", "COMPLETE" }) {
            KanataSqliteActivationPolicy.AdmissionDecision ok =
                    KanataSqliteActivationPolicy.evaluateP7Admission(
                            true, true, true, false, "READY", true, "FINALIZED",
                            cleanup, false, "gen-1", null, true, true);
            assertTrue(ok.open);
            assertEquals("READY", ok.reasonCode);

            KanataSqliteActivationPolicy.AdmissionDecision okExpected =
                    KanataSqliteActivationPolicy.evaluateP7Admission(
                            true, true, true, false, "READY", true, "FINALIZED",
                            cleanup, false, "gen-1", "gen-1", true, true);
            assertTrue(okExpected.open);
            assertEquals("READY", okExpected.reasonCode);
        }

        // Mismatched or empty expectedActiveGenerationId must refuse.
        for (String badExpected : new String[] { "", "gen-other" }) {
            KanataSqliteActivationPolicy.AdmissionDecision mismatch =
                    KanataSqliteActivationPolicy.evaluateP7Admission(
                            true, true, true, false, "READY", true, "FINALIZED",
                            "NONE", false, "gen-1", badExpected, true, true);
            assertFalse(mismatch.open);
            assertEquals("ACTIVE_GENERATION_MISMATCH", mismatch.reasonCode);
        }
    }

    @Test
    public void p7AdmissionRejectsUninitializedBlockedNonReadyNonFinalizedAndInvalidInputs() {
        KanataSqliteActivationPolicy.AdmissionDecision invalidIdentity =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        false, true, true, false, "READY", true, "FINALIZED",
                        "NONE", false, "gen-1", null, true, true);
        assertFalse(invalidIdentity.open);
        assertEquals("P7_IDENTITY_INVALID", invalidIdentity.reasonCode);

        KanataSqliteActivationPolicy.AdmissionDecision installMismatch =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        true, false, true, false, "READY", true, "FINALIZED",
                        "NONE", false, "gen-1", null, true, true);
        assertFalse(installMismatch.open);
        assertEquals("P7_IDENTITY_INVALID", installMismatch.reasonCode);

        KanataSqliteActivationPolicy.AdmissionDecision legacyOrRecovery =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        true, true, true, false, "READY", true, "FINALIZED",
                        "NONE", false, "gen-1", null, true, false);
        assertFalse(legacyOrRecovery.open);
        assertEquals("LEGACY_OR_RECOVERY_PRESENT", legacyOrRecovery.reasonCode);

        KanataSqliteActivationPolicy.AdmissionDecision blocked =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        true, true, true, true, "READY", true, "FINALIZED",
                        "NONE", false, "gen-1", null, true, true);
        assertFalse(blocked.open);
        assertEquals("TX_CONTROL_BLOCKED", blocked.reasonCode);

        KanataSqliteActivationPolicy.AdmissionDecision uninitialized =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        true, false, false, false, "UNINITIALIZED", false, null,
                        null, false, "", null, false, true);
        assertFalse(uninitialized.open);
        assertEquals("TX_CONTROL_UNINITIALIZED", uninitialized.reasonCode);

        for (String action : new String[] {
                "UNINITIALIZED", "BLOCKED_ABORT_GATE", "BLOCKED_ROLLBACK_PREPARED",
                "BLOCKED_REPLAY_PREVIOUS", "BLOCKED_REPLAY_TARGET", "BLOCKED_FINALIZED_CLEANUP_PENDING", "", null
        }) {
            KanataSqliteActivationPolicy.AdmissionDecision nonReady =
                    KanataSqliteActivationPolicy.evaluateP7Admission(
                            true, true, true, false, action, true, "FINALIZED",
                            "NONE", false, "gen-1", null, true, true);
            assertFalse(nonReady.open);
            assertEquals("RECOVERY_ACTION_NOT_READY", nonReady.reasonCode);
        }

        for (String state : new String[] { "GATE", "PREPARED", "DECISION", "", null }) {
            KanataSqliteActivationPolicy.AdmissionDecision nonFinalized =
                    KanataSqliteActivationPolicy.evaluateP7Admission(
                            true, true, true, false, "READY", true, state,
                            "NONE", false, "gen-1", null, true, true);
            assertFalse(nonFinalized.open);
            assertEquals("HEAD_NOT_FINALIZED", nonFinalized.reasonCode);
        }

        KanataSqliteActivationPolicy.AdmissionDecision noHead =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        true, true, true, false, "READY", false, "FINALIZED",
                        "NONE", false, "gen-1", null, true, true);
        assertFalse(noHead.open);
        assertEquals("HEAD_NOT_FINALIZED", noHead.reasonCode);

        for (String pendingStatus : new String[] { "PENDING", "", null }) {
            KanataSqliteActivationPolicy.AdmissionDecision pendingCleanup =
                    KanataSqliteActivationPolicy.evaluateP7Admission(
                            true, true, true, false, "READY", true, "FINALIZED",
                            pendingStatus, false, "gen-1", null, true, true);
            assertFalse(pendingCleanup.open);
            assertEquals("ROTATION_CLEANUP_PENDING", pendingCleanup.reasonCode);
        }

        KanataSqliteActivationPolicy.AdmissionDecision pendingParticipants =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        true, true, true, false, "READY", true, "FINALIZED",
                        "COMPLETE", true, "gen-1", null, true, true);
        assertFalse(pendingParticipants.open);
        assertEquals("ROTATION_CLEANUP_PENDING", pendingParticipants.reasonCode);

        for (String badGen : new String[] { "", "   ", " gen-1", "gen-1 ", null }) {
            KanataSqliteActivationPolicy.AdmissionDecision emptyGen =
                    KanataSqliteActivationPolicy.evaluateP7Admission(
                            true, true, true, false, "READY", true, "FINALIZED",
                            "NONE", false, badGen, null, true, true);
            assertFalse(emptyGen.open);
            assertEquals("EMPTY_OR_INVALID_GENERATION", emptyGen.reasonCode);
        }

        KanataSqliteActivationPolicy.AdmissionDecision unsafeRoute =
                KanataSqliteActivationPolicy.evaluateP7Admission(
                        true, true, true, false, "READY", true, "FINALIZED",
                        "NONE", false, "gen-1", null, false, true);
        assertFalse(unsafeRoute.open);
        assertEquals("GENERATION_ROUTE_UNVERIFIED", unsafeRoute.reasonCode);
    }

    @Test
    public void p7StorageTargetRejectsFallbackOnMissingAndEmptyStates() {
        // Uninitialized / missing control root must refuse fallback.
        KanataSqliteActivationPolicy.StorageTargetDecision missingOpen =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        true, false, false, false, "UNINITIALIZED", false, null, "", false);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, missingOpen.kind);
        assertEquals("DATABASE_ABSENT", missingOpen.refusalCode);

        KanataSqliteActivationPolicy.StorageTargetDecision missingCreate =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        true, true, false, false, "UNINITIALIZED", false, null, "", false);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, missingCreate.kind);
        assertEquals("STATE_UNKNOWN", missingCreate.refusalCode);

        // Initialized READY + FINALIZED genesis with empty/blank/null activeGenerationId must refuse fallback.
        for (String emptyGen : new String[] { "", "   ", null }) {
            KanataSqliteActivationPolicy.StorageTargetDecision emptyOpen =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            true, false, true, false, "READY", true, "FINALIZED", emptyGen, true);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, emptyOpen.kind);
            assertEquals("DATABASE_ABSENT", emptyOpen.refusalCode);

            KanataSqliteActivationPolicy.StorageTargetDecision emptyCreate =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            true, true, true, false, "READY", true, "FINALIZED", emptyGen, true);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, emptyCreate.kind);
            assertEquals("STATE_UNKNOWN", emptyCreate.refusalCode);
        }
    }

    @Test
    public void p7StorageTargetRejectsBlockedNonFinalizedAndMissingDiskFiles() {
        // Blocked control state must refuse even when head fields appear populated.
        for (boolean create : new boolean[] { false, true }) {
            KanataSqliteActivationPolicy.StorageTargetDecision blocked =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            true, create, true, true, "READY", true, "FINALIZED", "gen-1", true);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, blocked.kind);
            assertEquals("STATE_UNKNOWN", blocked.refusalCode);
        }

        // Missing head record or non-READY recoveryAction must refuse.
        KanataSqliteActivationPolicy.StorageTargetDecision noHead =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        true, false, true, false, "READY", false, "FINALIZED", "gen-1", true);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, noHead.kind);
        assertEquals("STATE_UNKNOWN", noHead.refusalCode);

        for (String action : new String[] { "UNINITIALIZED", "BLOCKED_ABORT_GATE", "BLOCKED_FINALIZED_CLEANUP_PENDING", "", null }) {
            KanataSqliteActivationPolicy.StorageTargetDecision nonReady =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            true, false, true, false, action, true, "FINALIZED", "gen-1", true);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, nonReady.kind);
            assertEquals("STATE_UNKNOWN", nonReady.refusalCode);
        }

        // Non-FINALIZED head states must refuse.
        for (String state : new String[] { "GATE", "PREPARED", "DECISION", "", null }) {
            KanataSqliteActivationPolicy.StorageTargetDecision nonFinalized =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            true, false, true, false, "READY", true, state, "gen-1", true);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, nonFinalized.kind);
            assertEquals("STATE_UNKNOWN", nonFinalized.refusalCode);
        }

        // Missing or unverified on-disk generation route must refuse.
        for (boolean create : new boolean[] { false, true }) {
            KanataSqliteActivationPolicy.StorageTargetDecision missingFiles =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            true, create, true, false, "READY", true, "FINALIZED", "gen-1", false);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, missingFiles.kind);
            assertEquals("STATE_UNKNOWN", missingFiles.refusalCode);
        }
    }

    @Test
    public void p7StorageTargetAllowsVerifiedFinalizedOpenAndRejectsCreate() {
        boolean p7Identity = KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                true, true, false, P7_PACKAGE);
        assertTrue(p7Identity);
        assertTrue(KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(
                true, true, false, P7_PACKAGE));

        KanataSqliteActivationPolicy.StorageTargetDecision openValid =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        p7Identity, false, true, false, "READY", true, "FINALIZED", "gen-1", true);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.AUTHORITATIVE, openValid.kind);
        assertEquals("", openValid.refusalCode);

        KanataSqliteActivationPolicy.StorageTargetDecision createExisting =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        p7Identity, true, true, false, "READY", true, "FINALIZED", "gen-1", true);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, createExisting.kind);
        assertEquals("INCOMPLETE_CREATION", createExisting.refusalCode);
    }

    @Test
    public void m2StorageTargetPreservesLegacyFallbackAndAuthoritativeBehavior() {
        assertFalse(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                true, false, true, M2_PACKAGE));

        // Uninitialized or empty active generation in M2 falls back to non-authoritative root.
        for (boolean create : new boolean[] { false, true }) {
            KanataSqliteActivationPolicy.StorageTargetDecision uninitFallback =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            false, create, false, false, "UNINITIALIZED", false, null, "", false);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.FALLBACK, uninitFallback.kind);

            KanataSqliteActivationPolicy.StorageTargetDecision emptyGenFallback =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            false, create, true, false, "READY", true, "FINALIZED", "", false);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.FALLBACK, emptyGenFallback.kind);
        }

        // Blocked in M2 still refuses with STATE_UNKNOWN.
        KanataSqliteActivationPolicy.StorageTargetDecision m2Blocked =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        false, false, true, true, "BLOCKED_ABORT_GATE", true, "GATE", "gen-1", false);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, m2Blocked.kind);
        assertEquals("STATE_UNKNOWN", m2Blocked.refusalCode);

        // Initialized M2 with active generation opens authoritative target and rejects create.
        KanataSqliteActivationPolicy.StorageTargetDecision m2Open =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        false, false, true, false, "READY", true, "FINALIZED", "gen-1", false);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.AUTHORITATIVE, m2Open.kind);

        KanataSqliteActivationPolicy.StorageTargetDecision m2Create =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        false, true, true, false, "READY", true, "FINALIZED", "gen-1", false);
        assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.REFUSE, m2Create.kind);
        assertEquals("INCOMPLETE_CREATION", m2Create.refusalCode);
    }
}
