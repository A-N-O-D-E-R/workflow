package com.anode.workflow.storage;

import com.anode.workflow.entities.sla.Milestone;
import com.anode.workflow.entities.workflows.WorkflowDefinition;
import com.anode.workflow.entities.workflows.WorkflowInfo;
import com.anode.workflow.stream.StreamState;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import jakarta.persistence.Transient;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.JacksonAnnotationIntrospector;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON form of everything the engine persists through its DAO, for stores that keep text (a
 * database column, a file, a cache) rather than live Java objects.
 *
 * <p>The engine writes five kinds of objects: the {@link WorkflowDefinition} of a case, its {@link
 * WorkflowInfo} (execution state), its SLA as a list of {@link Milestone}s, audit-log entries (JSON
 * strings) and, with streams, its {@link StreamState}. {@link #write} wraps each in an envelope
 * naming its kind; {@link #read} only rebuilds those five kinds, so a stored document can never make the reader instantiate an
 * arbitrary class.
 */
public final class WorkflowJson {

    /** Kinds of persisted objects. */
    public enum Kind {
        DEFINITION,
        INFO,
        SLA,
        TEXT,
        STREAM
    }

    /**
     * Field-based: the entities expose helper getters (setters objects, locks, derived values) that
     * are not state. Fields marked {@code transient} or JPA {@code @Transient} are runtime-only.
     */
    private static final ObjectMapper MAPPER =
            JsonMapper.builder()
                    .changeDefaultVisibility(
                            vc ->
                                    vc.withVisibility(PropertyAccessor.ALL, Visibility.NONE)
                                            .withVisibility(PropertyAccessor.FIELD, Visibility.ANY))
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .annotationIntrospector(
                            new JacksonAnnotationIntrospector() {
                                @Override
                                public boolean hasIgnoreMarker(
                                        MapperConfig<?> config, AnnotatedMember m) {
                                    return m.hasAnnotation(Transient.class)
                                            || super.hasIgnoreMarker(config, m);
                                }
                            })
                    .build();

    private static final JavaType SLA_TYPE =
            MAPPER.getTypeFactory().constructCollectionType(List.class, Milestone.class);

    private WorkflowJson() {}

    /** The kind the engine uses for {@code value}. */
    public static Kind kindOf(Object value) {
        return switch (value) {
            case WorkflowDefinition d -> Kind.DEFINITION;
            case WorkflowInfo i -> Kind.INFO;
            case List<?> l -> Kind.SLA;
            case String s -> Kind.TEXT;
            case StreamState s -> Kind.STREAM;
            default ->
                    throw new IllegalArgumentException(
                            "Not a workflow object: " + value.getClass().getName());
        };
    }

    /** Serializes {@code value} into a self-describing JSON document. */
    public static String write(Object value) {
        var envelope = MAPPER.createObjectNode();
        envelope.put("kind", kindOf(value).name());
        envelope.set("value", MAPPER.valueToTree(value));
        try {
            return MAPPER.writeValueAsString(envelope);
        } catch (JacksonException e) {
            throw new IllegalStateException("Cannot serialize " + value.getClass().getName(), e);
        }
    }

    /**
     * Rebuilds a value written by {@link #write}. {@code requested} is the type the engine asks
     * for; {@code Object.class} returns whatever was stored.
     */
    public static <T> T read(String json, Class<T> requested) {
        try {
            JsonNode envelope = MAPPER.readTree(json);
            Kind kind = Kind.valueOf(envelope.required("kind").asString());
            JsonNode value = envelope.required("value");
            Object result =
                    switch (kind) {
                        case DEFINITION -> MAPPER.treeToValue(value, WorkflowDefinition.class);
                        case INFO -> MAPPER.treeToValue(value, WorkflowInfo.class);
                        case SLA -> MAPPER.treeToValue(value, SLA_TYPE);
                        case TEXT -> value.asString();
                        case STREAM -> MAPPER.treeToValue(value, StreamState.class);
                    };
            return requested.cast(result);
        } catch (JacksonException e) {
            throw new IllegalStateException("Cannot read a workflow document", e);
        }
    }
}
