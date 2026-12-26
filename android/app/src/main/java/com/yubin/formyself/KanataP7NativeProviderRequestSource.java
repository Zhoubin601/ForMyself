package com.yubin.formyself;

import java.util.function.BooleanSupplier;

/** Native request factory for the already-retained exact public reply plans.
 * The caller must own the live Auth/SQLite worker, verify the same durable
 * pending receipt and native dispatch immediately before preparing the permit.
 * No bridge commands, credential reads, or transport registration. */
final class KanataP7NativeProviderRequestSource {
    private KanataP7NativeProviderRequestSource() {}
    private static void need(boolean ok) {
        if (!ok) throw new IllegalStateException("P7_PROVIDER_NATIVE_REQUEST_REFUSED");
    }

    private static KanataP7NativeProviderRequestPlan.Pending pending(KanataP7NativeProviderAttempt.Attempt a) {
        need(a != null && "pending".equals(a.status()) && a.finished() == null
                && a.usage() == null && a.output() == 0 && "".equals(a.error()) && "".equals(a.reason()));
        return new KanataP7NativeProviderRequestPlan.Pending(a.id(),a.model(),a.official(),a.transport(),a.input());
    }

    private static KanataP7NativeProviderRequestPlan.Failed previous(KanataP7NativeProviderAttempt.Attempt a) {
        if (a == null) return null;
        need("failed".equals(a.status()) && a.finished() != null && a.finished() >= a.started());
        return new KanataP7NativeProviderRequestPlan.Failed(a.id(),a.transport(),a.error(),a.output());
    }

    static String privateScope(KanataP7NativeReplyContextRehearsal.UiPrepared prepared) {
        need(prepared != null && prepared.plan() != null);
        var plan = prepared.plan();
        return KanataP7NativeProviderRequestPlan.scopeId("private",plan.world(),plan.conversation(),plan.source(),plan.speaker());
    }

    static String groupScope(KanataP7NativeReplyContextRehearsal.GroupRolePrepared prepared) {
        need(prepared != null && prepared.request() != null && prepared.request().selected() != null);
        var plan = prepared.request().selected();
        return KanataP7NativeProviderRequestPlan.scopeId("group",plan.world(),plan.conversation(),plan.source(),prepared.speaker());
    }

    static KanataP7NativeProviderRequestPlan.Permit privateReply(
            KanataP7NativeProviderRequestPlan.Gate gate, KanataP7NativeProviderRequestPlan.Binding binding, KanataP7NativeReplyContextRehearsal.UiPrepared prepared,
            KanataP7NativeProviderAttempt.Attempt pending, KanataP7NativeProviderAttempt.Attempt previous,
            String verifiedDispatchId, BooleanSupplier current) {
        need(gate != null && binding != null && binding.scopeId().equals(privateScope(prepared)) && prepared.proof() != null);
        return gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,
                binding,pending(pending),previous(previous),verifiedDispatchId,prepared.proof().promptMessages(),current);
    }

    static KanataP7NativeProviderRequestPlan.Permit groupReply(
            KanataP7NativeProviderRequestPlan.Gate gate, KanataP7NativeProviderRequestPlan.Binding binding, KanataP7NativeReplyContextRehearsal.GroupRolePrepared prepared,
            KanataP7NativeProviderAttempt.Attempt pending, KanataP7NativeProviderAttempt.Attempt previous,
            String verifiedDispatchId, BooleanSupplier current) {
        need(gate != null && binding != null && binding.scopeId().equals(groupScope(prepared)));
        return gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,
                binding,pending(pending),previous(previous),verifiedDispatchId,prepared.messages(),current);
    }
}
