package com.assistant.pipeline;

/** How one logged question ended, and which usage event that counts as. */
public enum QaOutcome {
    ANSWERED(UsageEventType.ANSWERED),
    NOT_IN_KNOWLEDGE_BASE(UsageEventType.UNABLE_TO_ANSWER),
    /** A pipeline stage failed (e.g. Bedrock unavailable); the visitor got an error message. */
    FAILED(UsageEventType.UNABLE_TO_ANSWER);

    private final UsageEventType usageEvent;

    QaOutcome(UsageEventType usageEvent) {
        this.usageEvent = usageEvent;
    }

    public UsageEventType usageEvent() {
        return usageEvent;
    }
}
