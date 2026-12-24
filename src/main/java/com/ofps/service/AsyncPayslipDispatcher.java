package com.ofps.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Runs payslip dispatch OFF the request/scheduler thread so a request never blocks while
 * N PDFs are rendered, encrypted and emailed. Lives in its own bean so the {@code @Async}
 * proxy actually applies (a self-invocation would run synchronously).
 *
 * Single-node only: an in-process @Async pool is fine for ~100 employees. For multi-node
 * / larger scale this should be a durable queue (e.g. a job table polled by workers, or
 * an external broker) so dispatch survives restarts and is not duplicated across nodes.
 */
@Component
public class AsyncPayslipDispatcher {

    @Autowired
    private PayslipDispatchService dispatchService;

    @Async
    public void dispatch(UUID runId, boolean retryOnly) {
        dispatch(runId, retryOnly, null);
    }

    /** {@code onlyEmployeeIds} null/empty = the whole run. */
    @Async
    public void dispatch(UUID runId, boolean retryOnly, java.util.Set<String> onlyEmployeeIds) {
        try {
            dispatchService.runDispatch(runId, retryOnly, onlyEmployeeIds);
        } catch (Exception e) {
            System.err.println("[PayslipDispatch] run " + runId + " dispatch aborted: " + e.getMessage());
            try {
                dispatchService.releaseUnfinished(runId, onlyEmployeeIds, "Dispatch aborted: " + e.getMessage());
            } catch (Exception ignored) { /* nothing more to do; the stale window frees the claim */ }
        }
    }
}
