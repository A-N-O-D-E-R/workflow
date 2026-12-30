package com.anode.workflow.service;

import com.anode.workflow.entities.steps.Step;
import com.anode.workflow.entities.workflows.WorkflowInfo;
import com.anode.workflow.mapper.AbstractMapper;
import com.anode.workflow.mapper.WorkflowInfoMapper;
import com.anode.workflow.service.runtime.RuntimeService;
import com.anode.workflow.storage.WorkflowStore;
import java.util.List;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

public class AuditLogService {
    public static void writeAuditLog(
            WorkflowStore dao,
            WorkflowInfo pi,
            Step lastStep,
            List<String> branches,
            String compName) {
        // write the process info as audit log
        long seq = dao.incrCounter("workflow_audit_log_counter-" + pi.getCaseId());
        String s = String.format("%05d", seq);
        String key =
                RuntimeService.AUDIT_LOG
                        + RuntimeService.SEP
                        + pi.getCaseId()
                        + "_"
                        + s
                        + "_"
                        + compName;

        if (lastStep != null) {
            pi.getSetter().setLastStepExecuted(lastStep);
        }
        ObjectNode d = WorkflowInfoMapper.toJson(pi);

        // special handling if the last unit executed was a route
        if (branches != null) {
            ArrayNode array = ((ObjectNode) d.get("process_info")).putArray("branches");
            branches.forEach(array::add);
        }

        // save document
        dao.saveOrUpdate(key, AbstractMapper.toPrettyJson(d));
    }
}
