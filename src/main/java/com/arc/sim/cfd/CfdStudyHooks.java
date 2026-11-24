package com.arc.sim.cfd;

/**
 * Run-scoped switches the panel passes to the study without widening its public API. Per thread, so two CFD jobs
 * running at the same time keep their own settings.
 */
final class CfdStudyHooks {
    static final ThreadLocal<Boolean> CONSISTENT = ThreadLocal.withInitial(() -> false);

    private CfdStudyHooks() {
    }
}
