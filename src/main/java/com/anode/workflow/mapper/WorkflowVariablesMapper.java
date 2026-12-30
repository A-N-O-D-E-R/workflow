package com.anode.workflow.mapper;

import com.anode.workflow.entities.workflows.WorkflowVariable.WorkflowVariableType;
import com.anode.workflow.entities.workflows.WorkflowVariable;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Reads the variables of a process-info document ({@code $.process_info.process_variables}). */
public class WorkflowVariablesMapper extends AbstractMapper {

    public static List<WorkflowVariable> toEntities(JsonNode d) {
        List<WorkflowVariable> list = new ArrayList<>();
        for (JsonNode node : d.path("process_info").path("process_variables")) {
            String name = text(node, "name");
            String value = text(node, "value");
            WorkflowVariableType pvt = WorkflowVariableType.valueOf(text(node, "type").toUpperCase());
            Object vo = WorkflowDefinitionMapper.getValueAsObject(pvt, value);
            list.add(new WorkflowVariable(name, pvt, vo));
        }
        return list;
    }
}
