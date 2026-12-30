package com.anode.workflow.stream;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Converts event payloads to and from JSON. */
final class StreamCodec {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private StreamCodec() {}

    static JsonNode encode(Object data) {
        return data instanceof JsonNode node ? node : JSON.valueToTree(data);
    }

    static <T> T decode(JsonNode data, Class<T> type) {
        return JSON.treeToValue(data, type);
    }

    /** Approximate serialized size, used to cap poll responses. */
    static int size(StreamItem item) {
        return item.topic().length() + item.data().toString().length() + 32;
    }
}
