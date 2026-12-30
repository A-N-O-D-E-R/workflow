package com.anode.workflow.mapper;

import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.json.JsonMapper;

/** Shared JSON plumbing for the mappers between JSON documents and workflow entities. */
public abstract class AbstractMapper {

    /** Mapper used to parse journey, SLA and process-info documents (comments allowed). */
    public static final JsonMapper JSON =
            JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();

    private static final ObjectWriter PRETTY =
            JSON.writer().with(
                    new DefaultPrettyPrinter()
                            .withObjectIndenter(new DefaultIndenter().withLinefeed("\n")));

    protected AbstractMapper() {}

    /** Parses {@code json} into a tree. */
    public static JsonNode parse(String json) {
        return JSON.readTree(json);
    }

    /** Pretty-printed form of {@code node}, with {@code \n} line feeds. */
    public static String toPrettyJson(JsonNode node) {
        return PRETTY.writeValueAsString(node);
    }

    /** Text of {@code node.field}, or {@code null} if absent or JSON null. */
    protected static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return (v == null || v.isNull()) ? null : v.asString();
    }
}
