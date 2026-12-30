package com.anode.workflow.mapper;

import com.anode.workflow.entities.steps.responses.StepResponseType;
import com.anode.workflow.entities.workflows.paths.ExecPath.ExecPathStatus;
import com.anode.workflow.entities.workflows.paths.ExecPath;
import com.anode.workflow.service.ErrorHandler;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Reads the execution paths of a process-info document ({@code $.process_info.exec_paths}). */
public class ExecPathMapper extends AbstractMapper {

    public static List<ExecPath> toEntity(JsonNode d) {
        List<ExecPath> execPaths = new ArrayList<>();
        for (JsonNode node : d.path("process_info").path("exec_paths")) {
            ErrorHandler et = new ErrorHandler();
            JsonNode error = node.path("error");
            String errorCode = text(error, "code");
            if (errorCode != null) {
                et.setErrorCode(Integer.valueOf(errorCode));
                et.setErrorMessage(text(error, "message"));
                et.setErrorDetails(text(error, "details"));
                et.setRetryable(error.path("is_retryable").asBoolean());
            }

            String surt = text(node, "unit_response_type");
            StepResponseType urt = surt == null ? null : StepResponseType.valueOf(surt.toUpperCase());

            ExecPath ep = new ExecPath(text(node, "name"));
            ep.set(
                    ExecPathStatus.valueOf(text(node, "status").toUpperCase()),
                    text(node, "step"),
                    urt);
            ep.setPendWorkBasket(text(node, "pend_workbasket"));
            ep.setPendError(et);
            ep.setPrevPendWorkBasket(text(node, "prev_pend_workbasket"));
            ep.setTbcSlaWorkBasket(text(node, "tbc_sla_workbasket"));
            execPaths.add(ep);
        }
        return execPaths;
    }
}
