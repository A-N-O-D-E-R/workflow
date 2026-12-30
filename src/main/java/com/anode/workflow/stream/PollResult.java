package com.anode.workflow.stream;

import java.util.List;

/**
 * Answer to one {@link WorkflowStreams#poll poll}.
 *
 * @param items events at or after the requested offset, on the requested topics, in offset order
 * @param nextOffset offset to poll from next; past every event examined, including events on other
 *     topics
 * @param closed whether the stream is closed and {@code nextOffset} is its end
 * @param capped whether the response stopped at {@link StreamOptions#maxPollBytes()} with more
 *     events available
 * @param truncated whether the requested offset had been truncated away and the poll started at
 *     the oldest event still kept
 */
public record PollResult(
        List<StreamItem> items, long nextOffset, boolean closed, boolean capped, boolean truncated) {}
