package com.anode.workflow.stream;

/**
 * Publishing handle for one case's stream, as given to tasks and routes by {@code
 * WorkflowContext.getStream()}. {@link #publish} appends at once; {@link #publisher()} creates a
 * buffered publisher for high-rate output.
 */
public final class CaseStream {

    private final WorkflowStreams streams;
    private final String caseId;

    CaseStream(WorkflowStreams streams, String caseId) {
        this.streams = streams;
        this.caseId = caseId;
    }

    public String caseId() {
        return caseId;
    }

    /** Appends an event right away. */
    public void publish(String topic, Object data) {
        streams.publish(caseId, topic, data);
    }

    /** Appends an event of a typed topic right away. */
    public <T> void publish(Topic<T> topic, T data) {
        streams.publish(caseId, topic, data);
    }

    /** New buffered publisher for this case; close it when done. */
    public StreamPublisher publisher() {
        return streams.publisher(caseId);
    }

    /** New buffered publisher for this case; close it when done. */
    public StreamPublisher publisher(PublisherOptions options) {
        return streams.publisher(caseId, options);
    }
}
