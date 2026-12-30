package com.anode.workflow.stream;

/** A batch of events could not be written to the stream within the retry window and was dropped. */
public class StreamPublishException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public StreamPublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
