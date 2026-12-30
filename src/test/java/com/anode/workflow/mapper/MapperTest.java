package com.anode.workflow.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anode.workflow.TestResources;
import com.anode.workflow.entities.sla.Milestone;
import com.anode.workflow.entities.steps.Step.StepType;
import com.anode.workflow.entities.workflows.WorkflowDefinition;
import com.anode.workflow.exceptions.WorkflowRuntimeException;
import java.util.List;
import org.junit.jupiter.api.Test;

class MapperTest {

    private static String resource(String name) {
        return TestResources.getResourceAsString(MapperTest.class, "/workflow_service/" + name);
    }

    @Test
    void validJourneyPassesValidation() {
        assertThatCode(
                        () ->
                                WorkflowDefinitionMapper.validateJourneyDefinition(
                                        resource("parallel_test.json")))
                .doesNotThrowAnyException();
    }

    @Test
    void unknownFieldIsRejected() {
        String json =
                """
                {"journey": {"name": "j", "flow": [{"name": "a", "component": "c", "next": "end", "colour": "red"}]}}
                """;
        assertThatThrownBy(() -> WorkflowDefinitionMapper.validateJourneyDefinition(json))
                .isInstanceOf(WorkflowRuntimeException.class)
                .hasMessageContaining("$.journey.flow[0].colour");
    }

    @Test
    void nonStringLeafIsRejected() {
        String json =
                """
                {"journey": {"name": "j", "flow": [{"name": "a", "component": "c", "next": 3}]}}
                """;
        assertThatThrownBy(() -> WorkflowDefinitionMapper.validateJourneyDefinition(json))
                .isInstanceOf(WorkflowRuntimeException.class)
                .hasMessageContaining("$.journey.flow[0].next");
    }

    @Test
    void danglingNextIsRejected() {
        String json =
                """
                {"journey": {"name": "j", "flow": [{"name": "a", "component": "c", "next": "b"}]}}
                """;
        assertThatThrownBy(() -> WorkflowDefinitionMapper.validateJourneyDefinition(json))
                .isInstanceOf(WorkflowRuntimeException.class)
                .hasMessageContaining("next name -> b");
    }

    @Test
    void journeyMapsStepsAndTypes() {
        WorkflowDefinition d =
                WorkflowDefinitionMapper.toEntity(
                        AbstractMapper.parse(resource("parallel_test.json")));
        assertThat(d.getName()).isEqualTo("parallel_test");
        assertThat(d.getStep("start").getType()).isEqualTo(StepType.TASK);
        assertThat(d.getStep("route_1").getType()).isEqualTo(StepType.P_ROUTE);
    }

    @Test
    void milestonesRoundTripThroughJson() {
        List<Milestone> sla =
                MilestoneMapper.toEntities(AbstractMapper.parse(resource("test_journey_sla.json")));
        assertThat(sla).isNotEmpty();

        List<Milestone> again = MilestoneMapper.toEntities(MilestoneMapper.toJson(sla));

        assertThat(again)
                .usingRecursiveFieldByFieldElementComparator()
                .containsExactlyElementsOf(sla);
    }
}
