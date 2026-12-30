package com.anode.workflow.mapper;

import com.anode.workflow.entities.workflows.WorkflowInfo;
import com.anode.workflow.entities.workflows.WorkflowVariable;
import com.anode.workflow.entities.workflows.paths.ExecPath;
import com.anode.workflow.service.ErrorHandler;
import java.time.Instant;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Writes a {@link WorkflowInfo} as a process-info document (audit log). */
public class WorkflowInfoMapper extends AbstractMapper {

    public static ObjectNode toJson(WorkflowInfo info) {

        if (info == null) {
            return null;
        }
        ObjectNode root = JSON.createObjectNode();
        ObjectNode d = root.putObject("process_info");

        // write last executed unit details
        if (info.getLastUnitExecuted() == null) {
            d.put("last_executed_step", "");
            d.put("last_executed_comp_name", "");
        } else {
            d.put("last_executed_step", info.getLastUnitExecuted().getName());
            d.put("last_executed_comp_name", info.getLastUnitExecuted().getComponentName());
        }

        // write pend info
        d.put("pend_exec_path", info.getPendExecPath());

        // write ts
        d.put("ts", Instant.now().toEpochMilli());

        // write isComplete status
        d.put("is_complete", info.getIsComplete());

        // write process variables
        ArrayNode vars = d.putArray("process_variables");
        for (WorkflowVariable var : info.getVariablesMap().values()) {
            vars.addObject()
                    .put("name", var.getName())
                    .put("value", var.getValue().toString())
                    .put("type", var.getType().toString().toLowerCase());
        }

        // write execution paths
        ArrayNode paths = d.putArray("exec_paths");
        synchronized (info.getExecPaths()) {
            for (ExecPath path : info.getExecPaths()) {
                ObjectNode p = paths.addObject();
                p.put("name", path.getName());
                p.put("status", path.getStatus().toString().toLowerCase());

                String s = path.getStep();
                p.put("step", s);
                p.put(
                        "comp_name",
                        s.equals("end")
                                ? s
                                : info.getWorkflowDefinition().getStep(s).getComponentName());
                p.put("pend_workbasket", path.getPendWorkBasket());
                p.put("ticket", path.getTicket());

                ErrorHandler et = path.getPendError();
                p.putObject("pend_error")
                        .put("code", et.getErrorCodeAsString())
                        .put("message", et.getErrorMessage())
                        .put("details", et.getErrorMessage())
                        .put("is_retyable", et.isRetryable());

                p.put("prev_pend_workbasket", path.getPrevPendWorkBasket());
                p.put("tbc_sla_workbasket", path.getTbcSlaWorkBasket());

                if (path.getStepResponseType() != null) {
                    p.put(
                            "unit_response_type",
                            path.getStepResponseType().toString().toLowerCase());
                }
            }
        }

        // write ticket info
        if (info.getTicket() != null) {
            d.put("ticket", info.getTicket());
        }

        return root;
    }
}
