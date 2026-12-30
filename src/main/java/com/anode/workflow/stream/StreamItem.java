package com.anode.workflow.stream;

import tools.jackson.databind.JsonNode;

/**
 * One event in a workflow stream.
 *
 * @param offset position in the stream; fixed once written, the same on every read
 * @param topic label given by the publisher
 * @param data event payload as JSON; decode it with {@link Topic#decode(StreamItem)}
 * @param publishedAt epoch milliseconds at which the event entered the stream
 */
public record StreamItem(long offset, String topic, JsonNode data, long publishedAt) {}
