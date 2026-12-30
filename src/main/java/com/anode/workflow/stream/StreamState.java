package com.anode.workflow.stream;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Persisted state of one case's stream: the retained events, the offset of the first of them, the
 * deduplication record of each publisher, and whether the stream is closed. Stored through the
 * {@code WorkflowStore} under {@link WorkflowStreams#STREAM}{@code + SEP + caseId}; applications
 * only need it to persist it.
 */
public final class StreamState {

    /** Offset of {@code items.get(0)}; everything below was truncated. */
    long baseOffset;

    List<StreamItem> items = new ArrayList<>();

    /** Publisher id -> last batch sequence written and when. */
    Map<String, PublisherMark> publishers = new HashMap<>();

    boolean closed;

    StreamState() {}

    /** Offset the next event will get. */
    long headOffset() {
        return baseOffset + items.size();
    }

    /** Last batch written by a publisher. */
    record PublisherMark(long sequence, long lastSeenAt) {}
}
