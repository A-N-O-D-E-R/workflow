package com.anode.workflow.stream;

import static org.assertj.core.api.Assertions.assertThat;

import com.anode.workflow.TestHandler;
import com.anode.workflow.TestResources;
import com.anode.workflow.WorkflowService;
import com.anode.workflow.entities.steps.InvokableTask;
import com.anode.workflow.entities.steps.responses.StepResponseType;
import com.anode.workflow.entities.steps.responses.TaskResponse;
import com.anode.workflow.entities.workflows.WorkflowContext;
import com.anode.workflow.entities.workflows.WorkflowDefinition;
import com.anode.workflow.mapper.AbstractMapper;
import com.anode.workflow.mapper.WorkflowDefinitionMapper;
import com.anode.workflow.service.WorkflowComponantFactory;
import com.anode.workflow.service.runtime.RuntimeService;
import com.anode.workflow.stream.LifecycleEvent.Type;
import com.anode.workflow.test_durable.JsonDao;
import java.io.Serializable;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A case with a stream hub: tasks publish, the engine publishes its lifecycle and closes the stream. */
class WorkflowStreamIntegrationTest {

    record Progress(String step, int percent) {}

    static final Topic<Progress> PROGRESS = Topic.of("progress", Progress.class);

    private final Map<Serializable, String> rows = new ConcurrentHashMap<>();
    private final WorkflowStreams streams =
            new WorkflowStreams(new JsonDao(rows), StreamOptions.DEFAULT.withLifecycleEvents(true));

    @BeforeAll
    static void init() {
        WorkflowService.init(10, 30000, "-");
    }

    @AfterEach
    void close() {
        streams.close();
    }

    /** Every task reports progress through its case stream; step3 completes, then the case pends once. */
    static final class ReportingFactory implements WorkflowComponantFactory {
        private boolean pended;

        @Override
        public Object getObject(WorkflowContext ctx) {
            return (InvokableTask)
                    () -> {
                        CaseStream stream = ctx.getStream();
                        try (StreamPublisher tokens = stream.publisher()) {
                            tokens.publish("tokens", ctx.getStepName() + "-a");
                            tokens.publish("tokens", ctx.getStepName() + "-b");
                        }
                        stream.publish(PROGRESS, new Progress(ctx.getStepName(), 100));
                        if (ctx.getStepName().equals("step3") && !pended) {
                            pended = true;
                            return new TaskResponse(StepResponseType.OK_PEND, "", "review");
                        }
                        return new TaskResponse(StepResponseType.OK_PROCEED, "", "");
                    };
        }
    }

    private RuntimeService runtime(ReportingFactory factory) {
        return WorkflowService.instance()
                .getRunTimeService(new JsonDao(rows), factory, new TestHandler(), null)
                .setStreams(streams);
    }

    @Test
    void subscriberSeesTaskOutputAndLifecycleUntilTheCaseCompletes() throws Exception {
        WorkflowDefinition journey =
                WorkflowDefinitionMapper.toEntity(
                        AbstractMapper.parse(
                                TestResources.getResourceAsString(
                                        getClass(), "/workflow_service/journey_00_linear.json")));
        CompletableFuture<List<StreamItem>> subscriber =
                CompletableFuture.supplyAsync(
                        () -> streams.subscribe("S1").pollCooldown(Duration.ofMillis(10)).stream().toList());

        ReportingFactory factory = new ReportingFactory();
        runtime(factory).startCase("S1", journey, null, null);
        assertThat(streams.isClosed("S1")).isFalse();
        runtime(factory).resumeCase("S1");

        List<StreamItem> items = subscriber.get(10, TimeUnit.SECONDS);
        assertThat(streams.isClosed("S1")).isTrue();

        List<Type> lifecycle =
                items.stream()
                        .filter(i -> i.topic().equals(WorkflowStreams.LIFECYCLE_TOPIC))
                        .map(i -> WorkflowStreams.LIFECYCLE.decode(i).type())
                        .toList();
        assertThat(lifecycle.getFirst()).isEqualTo(Type.CASE_STARTED);
        assertThat(lifecycle).containsSubsequence(Type.CASE_PENDED, Type.CASE_RESUMED);
        assertThat(lifecycle.getLast()).isEqualTo(Type.CASE_COMPLETED);

        LifecycleEvent pend =
                items.stream()
                        .filter(i -> i.topic().equals(WorkflowStreams.LIFECYCLE_TOPIC))
                        .map(WorkflowStreams.LIFECYCLE::decode)
                        .filter(e -> e.type() == Type.CASE_PENDED)
                        .findFirst()
                        .orElseThrow();
        assertThat(pend.workBasket()).isEqualTo("review");
        assertThat(pend.step()).isEqualTo("step3");

        assertThat(
                        items.stream()
                                .filter(i -> i.topic().equals("progress"))
                                .map(i -> PROGRESS.decode(i).step()))
                .containsExactly("start", "step2", "step3", "step4");
        // each task's buffered events arrive together and in order, before its progress event
        assertThat(items.stream().filter(i -> i.topic().equals("tokens")).map(i -> i.data().asString()))
                .startsWith("start-a", "start-b", "step2-a", "step2-b");
        assertThat(items).extracting(StreamItem::offset).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void withoutLifecycleEventsTheStreamStillClosesOnCompletion() throws Exception {
        WorkflowStreams quiet = new WorkflowStreams(new JsonDao(rows));
        try {
            WorkflowDefinition journey =
                    WorkflowDefinitionMapper.toEntity(
                            AbstractMapper.parse(
                                    TestResources.getResourceAsString(
                                            getClass(), "/workflow_service/journey_00_linear.json")));
            ReportingFactory factory = new ReportingFactory();
            factory.pended = true;
            WorkflowService.instance()
                    .getRunTimeService(new JsonDao(rows), factory, new TestHandler(), null)
                    .setStreams(quiet)
                    .startCase("S2", journey, null, null);

            List<String> topics = quiet.subscribe("S2").stream().map(StreamItem::topic).distinct().toList();
            assertThat(topics).containsExactlyInAnyOrder("tokens", "progress");
            assertThat(quiet.isClosed("S2")).isTrue();
        } finally {
            quiet.close();
        }
    }
}
