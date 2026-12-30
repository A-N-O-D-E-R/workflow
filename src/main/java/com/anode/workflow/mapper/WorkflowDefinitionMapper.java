package com.anode.workflow.mapper;

import com.anode.workflow.entities.steps.Branch;
import com.anode.workflow.entities.steps.Join;
import com.anode.workflow.entities.steps.Pause;
import com.anode.workflow.entities.steps.Persist;
import com.anode.workflow.entities.steps.Route;
import com.anode.workflow.entities.steps.Step.StepType;
import com.anode.workflow.entities.steps.Step;
import com.anode.workflow.entities.steps.Task;
import com.anode.workflow.entities.tickets.Ticket;
import com.anode.workflow.entities.workflows.WorkflowDefinition;
import com.anode.workflow.entities.workflows.WorkflowVariable.WorkflowVariableType;
import com.anode.workflow.entities.workflows.WorkflowVariable;
import com.anode.workflow.exceptions.WorkflowRuntimeException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Builds a {@link WorkflowDefinition} from a journey JSON document and validates such documents. */
public class WorkflowDefinitionMapper extends AbstractMapper {

    /** Shape of a journey document: leaves are {@code {"type": ..., "regex": ...}} descriptors. */
    private static final JsonNode JOURNEY_MODEL = loadModel("/workflow/models/workflow_journey.json");

    public static WorkflowDefinition toEntity(JsonNode d) {

        WorkflowDefinition pd = new WorkflowDefinition();
        JsonNode journey = d.path("journey");

        pd.setName(text(journey, "name"));

        // process variables
        if (journey.has("process_variables")) {
            List<WorkflowVariable> list = new ArrayList<>();
            for (JsonNode pvNode : journey.path("process_variables")) {
                String name = text(pvNode, "name");
                String value = text(pvNode, "value");
                String type = text(pvNode, "type");
                WorkflowVariableType pvt = WorkflowVariableType.valueOf(type.toUpperCase());
                list.add(new WorkflowVariable(name, pvt, getValueAsObject(pvt, value)));
            }
            pd.setWorkflowVariables(list);
        }

        // tickets
        for (JsonNode ticketNode : journey.path("tickets")) {
            pd.setTicket(new Ticket(text(ticketNode, "name"), text(ticketNode, "step")));
        }

        // flows
        for (JsonNode stepNode : journey.path("flow")) {
            String s = text(stepNode, "type");
            StepType type = (s == null) ? StepType.TASK : StepType.valueOf(s.toUpperCase());

            Step unit =
                    switch (type) {
                        case TASK -> getTask(stepNode);
                        case S_ROUTE, P_ROUTE, P_ROUTE_DYNAMIC -> getRoute(stepNode, type);
                        case PAUSE -> new Pause(text(stepNode, "name"), text(stepNode, "next"));
                        case PERSIST -> new Persist(text(stepNode, "name"), text(stepNode, "next"));
                        case P_JOIN -> new Join(text(stepNode, "name"), text(stepNode, "next"));
                    };

            pd.addStep(unit);
        }

        return pd;
    }

    protected static Object getValueAsObject(WorkflowVariableType type, String value) {
        Object vo = null;

        switch (type) {
            case BOOLEAN:
                {
                    vo = Boolean.valueOf(value);
                    break;
                }

            case LONG:
                {
                    vo = Long.valueOf(value);
                    break;
                }

            case INTEGER:
                {
                    vo = Integer.valueOf(value);
                    break;
                }

            case STRING:
                {
                    vo = value;
                    break;
                }
        }

        return vo;
    }

    private static Step getTask(JsonNode step) {
        return new Task(
                text(step, "name"),
                text(step, "component"),
                text(step, "next"),
                text(step, "user_data"));
    }

    private static Step getRoute(JsonNode step, StepType type) {
        String name = text(step, "name");
        String component = text(step, "component");
        String userData = text(step, "user_data");
        String next = text(step, "next");
        boolean hasBranches = step.has("branches");

        if ((type == StepType.P_ROUTE) && (next != null)) {
            throw new WorkflowRuntimeException("A parallel route cannot have next specified");
        }

        if ((type == StepType.P_ROUTE_DYNAMIC) && hasBranches) {
            throw new WorkflowRuntimeException(
                    "A dynamic parallel route cannot have branches specified");
        }

        if (next != null) {
            return new Route(name, component, userData, next, type);
        }
        Map<String, Branch> branches = new HashMap<>();
        for (JsonNode branchNode : step.path("branches")) {
            String bname = text(branchNode, "name");
            branches.put(bname, new Branch(bname, text(branchNode, "next")));
        }
        return new Route(name, component, userData, branches, type);
    }

    public static void validateJourneyDefinition(String journeyDefn) {
        validateJourneyDefinition(parse(journeyDefn));
    }

    public static void validateJourneyDefinition(JsonNode jd) {

        // we will check the following:
        // check against the model
        // check that each step name is unique
        // check that next of each step points to a valid step
        // check that branch names are unique
        // check that each branch points to a valid step

        JsonNode journey = jd.path("journey");
        String journeyName = text(journey, "name");

        // validate against model
        List<String> errors = new ArrayList<>();
        validateAgainstModel(JOURNEY_MODEL, jd, "$", errors);
        if (!errors.isEmpty()) {
            throw new WorkflowRuntimeException(
                    "Journey definition does not match the model. Journey name -> "
                            + journeyName
                            + ", errors -> "
                            + errors);
        }

        // build a set of steps and validate if any is repeated
        Set<String> steps = new HashSet<>();
        for (JsonNode stepNode : journey.path("flow")) {
            String stepName = text(stepNode, "name");
            if (steps.contains(stepName)) {
                throw new WorkflowRuntimeException(
                        "More than one occurrence(s) of a step name found. Journey name -> "
                                + journeyName
                                + ", step name -> "
                                + stepName);
            }
            steps.add(stepName);
        }
        if (steps.contains("end")) {
            throw new WorkflowRuntimeException(
                    "Step name cannot be end. Journey name ->" + journeyName);
        }
        steps.add("end"); // this is required for later

        // check that the next of each step points to a valid step
        for (JsonNode stepNode : journey.path("flow")) {
            String stepName = text(stepNode, "name");
            String nextName = text(stepNode, "next");
            if (nextName == null) {
                continue;
            }
            if (!steps.contains(nextName)) {
                throw new WorkflowRuntimeException(
                        "Next step name specified in a step is not defined. Journey name -> "
                                + journeyName
                                + ", step name -> "
                                + stepName
                                + ", next name -> "
                                + nextName);
            }
        }

        // check that branch names are unique and point to valid steps
        for (JsonNode stepNode : journey.path("flow")) {
            if (!stepNode.has("branches")) {
                continue;
            }
            String stepName = text(stepNode, "name");
            for (JsonNode branchNode : stepNode.path("branches")) {
                // check for branch name uniqueness
                String branchName = text(branchNode, "name");
                if (steps.contains(branchName)) {
                    throw new WorkflowRuntimeException(
                            "More than one occurrence(s) of a name in a branch found. Journey name"
                                    + " -> "
                                    + journeyName
                                    + ", step name -> "
                                    + stepName
                                    + ", branch name -> "
                                    + branchName);
                }

                // check next pointing
                String nextName = text(branchNode, "next");
                if (!steps.contains(nextName)) {
                    throw new WorkflowRuntimeException(
                            "Next step name specified in branch does not exist. Journey name -> "
                                    + journeyName
                                    + ", step name -> "
                                    + stepName
                                    + ", branch name -> "
                                    + branchName
                                    + ", next name -> "
                                    + nextName);
                }
            }
        }
    }

    /**
     * Checks that every field of {@code doc} is declared in {@code model} with a matching shape,
     * and that leaf values match their declared type and regex.
     */
    private static void validateAgainstModel(
            JsonNode model, JsonNode doc, String path, List<String> errors) {
        if (doc.isArray()) {
            if (!model.isArray()) {
                errors.add(path + " -> array not expected");
                return;
            }
            for (int i = 0; i < doc.size(); i++) {
                validateAgainstModel(model.get(0), doc.get(i), path + "[" + i + "]", errors);
            }
        } else if (doc.isObject()) {
            if (!model.isObject()) {
                errors.add(path + " -> object not expected");
                return;
            }
            for (Map.Entry<String, JsonNode> field : doc.properties()) {
                String fieldPath = path + "." + field.getKey();
                JsonNode fieldModel = model.get(field.getKey());
                if (fieldModel == null) {
                    errors.add(fieldPath + " -> path not found in data model");
                } else {
                    validateAgainstModel(fieldModel, field.getValue(), fieldPath, errors);
                }
            }
        } else if (!doc.isNull()) {
            if (!model.isString()) {
                errors.add(path + " -> value not expected");
                return;
            }
            JsonNode descriptor = parse(model.asString());
            String type = text(descriptor, "type");
            boolean typeOk =
                    switch (type == null ? "string" : type) {
                        case "string" -> doc.isString();
                        case "integer", "long" -> doc.isIntegralNumber();
                        case "decimal" -> doc.isNumber();
                        case "boolean" -> doc.isBoolean();
                        default -> true;
                    };
            if (!typeOk) {
                errors.add(path + " -> expected type " + type);
                return;
            }
            String regex = text(descriptor, "regex");
            if (regex != null && !Pattern.matches(regex, doc.asString())) {
                errors.add(path + " -> value does not match " + regex);
            }
        }
    }

    private static JsonNode loadModel(String resource) {
        try (InputStream is = WorkflowDefinitionMapper.class.getResourceAsStream(resource)) {
            if (is == null) {
                throw new IllegalStateException("Missing model resource " + resource);
            }
            return parse(new String(is.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
