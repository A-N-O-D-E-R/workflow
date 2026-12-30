package com.anode.workflow.stream;

/**
 * Case or step event published by the engine to {@link WorkflowStreams#LIFECYCLE_TOPIC} when
 * {@link StreamOptions#lifecycleEvents()} is on.
 *
 * @param type what happened
 * @param step step name, if any
 * @param component component name of the step, if any
 * @param execPath execution path the step ran on
 * @param workBasket work basket the case pended into ({@code CASE_PENDED}), or the one a step
 *     asked for
 * @param response step response type ({@code STEP_COMPLETED} only), e.g. {@code OK_PROCEED}
 */
public record LifecycleEvent(
        Type type,
        String step,
        String component,
        String execPath,
        String workBasket,
        String response) {

    public enum Type {
        CASE_STARTED,
        CASE_RESUMED,
        CASE_PENDED,
        CASE_COMPLETED,
        CASE_REOPENED,
        TICKET_RAISED,
        PERSISTED,
        STEP_STARTED,
        STEP_COMPLETED
    }
}
