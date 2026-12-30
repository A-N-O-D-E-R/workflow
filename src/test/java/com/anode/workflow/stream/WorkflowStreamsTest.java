package com.anode.workflow.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anode.workflow.MemoryDao;
import com.anode.workflow.WorkflowService;
import com.anode.workflow.storage.WorkflowStore;
import com.anode.workflow.stream.WorkflowStreams.Pending;
import com.anode.workflow.test_durable.JsonDao;
import java.io.Serializable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

class WorkflowStreamsTest {

    record Progress(int percent) {}

    static final Topic<Progress> PROGRESS = Topic.of("progress", Progress.class);
    static final Duration SHORT = Duration.ofMillis(50);

    private final List<WorkflowStreams> hubs = new ArrayList<>();

    @BeforeAll
    static void init() {
        WorkflowService.init(10, 30000, "-");
    }

    @AfterEach
    void closeHubs() {
        hubs.forEach(WorkflowStreams::close);
    }

    private WorkflowStreams hub(WorkflowStore store) {
        return hub(store, StreamOptions.DEFAULT);
    }

    private WorkflowStreams hub(WorkflowStore store, StreamOptions options) {
        WorkflowStreams h = new WorkflowStreams(store, options);
        hubs.add(h);
        return h;
    }

    private static List<String> topics(PollResult r) {
        return r.items().stream().map(StreamItem::topic).toList();
    }

    @Test
    void publishedEventsGetConsecutiveOffsetsAndDecode() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        streams.publish("c1", PROGRESS, new Progress(10));
        streams.publish("c1", "log", "hello");
        streams.publish("c1", PROGRESS, new Progress(20));

        PollResult r = streams.poll("c1", 0, null, SHORT);

        assertThat(r.items()).extracting(StreamItem::offset).containsExactly(0L, 1L, 2L);
        assertThat(PROGRESS.decode(r.items().get(2))).isEqualTo(new Progress(20));
        assertThat(r.items().get(1).data().asString()).isEqualTo("hello");
        assertThat(r.nextOffset()).isEqualTo(3);
        assertThat(streams.headOffset("c1")).isEqualTo(3);
    }

    @Test
    void topicFilterSkipsOtherTopicsButAdvancesTheOffset() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        streams.publish("c1", "a", 1);
        streams.publish("c1", "b", 2);
        streams.publish("c1", "a", 3);
        streams.publish("c1", "b", 4);

        PollResult r = streams.poll("c1", 0, List.of("b"), SHORT);

        assertThat(r.items()).extracting(StreamItem::offset).containsExactly(1L, 3L);
        assertThat(r.nextOffset()).isEqualTo(4);
        assertThat(streams.poll("c1", r.nextOffset(), List.of("b"), SHORT).items()).isEmpty();
    }

    @Test
    void pollTimesOutEmptyWhenNothingArrives() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        long start = System.nanoTime();
        PollResult r = streams.poll("c1", 0, null, Duration.ofMillis(200));
        assertThat(r.items()).isEmpty();
        assertThat(r.closed()).isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(190));
    }

    @Test
    void waitingPollWakesAsSoonAsAnEventIsAppendedInThisJvm() throws Exception {
        WorkflowStreams streams =
                hub(new MemoryDao(), StreamOptions.DEFAULT.withStoreRecheckInterval(Duration.ofSeconds(30)));
        CompletableFuture<PollResult> poll =
                CompletableFuture.supplyAsync(() -> pollQuietly(streams, "c1", 0, Duration.ofSeconds(20)));
        Thread.sleep(100);
        long start = System.nanoTime();
        streams.publish("c1", "t", "x");

        PollResult r = poll.get(5, TimeUnit.SECONDS);

        assertThat(r.items()).hasSize(1);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void waitingPollSeesEventsAppendedThroughAnotherHubSharingTheStore() throws Exception {
        Map<Serializable, String> rows = new ConcurrentHashMap<>();
        StreamOptions fastRecheck = StreamOptions.DEFAULT.withStoreRecheckInterval(Duration.ofMillis(50));
        WorkflowStreams reader = hub(new JsonDao(rows), fastRecheck);
        WorkflowStreams writer = hub(new JsonDao(rows), fastRecheck);
        CompletableFuture<PollResult> poll =
                CompletableFuture.supplyAsync(() -> pollQuietly(reader, "c1", 0, Duration.ofSeconds(10)));
        Thread.sleep(100);
        writer.publish("c1", "t", "from-other-jvm");

        assertThat(poll.get(5, TimeUnit.SECONDS).items())
                .extracting(i -> i.data().asString())
                .containsExactly("from-other-jvm");
    }

    @Test
    void subscriptionEndsWhenTheClosedStreamIsDrainedAndResumesFromItsOffset() {
        WorkflowStreams streams = hub(new MemoryDao());
        for (int i = 0; i < 5; i++) {
            streams.publish("c1", PROGRESS, new Progress(i * 20));
        }
        streams.close("c1");

        long resumeAt;
        try (StreamSubscription sub = streams.subscribe("c1").pollCooldown(Duration.ZERO)) {
            var it = sub.iterator();
            it.next();
            it.next();
            resumeAt = sub.offset();
        }
        assertThat(resumeAt).isEqualTo(2);

        List<Progress> rest =
                streams.subscribe("c1").fromOffset(resumeAt).stream().map(PROGRESS::decode).toList();
        assertThat(rest).containsExactly(new Progress(40), new Progress(60), new Progress(80));
    }

    @Test
    void subscriberFollowsALiveStreamUntilItIsClosed() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        CompletableFuture<List<Long>> received =
                CompletableFuture.supplyAsync(
                        () -> streams.subscribe("c1").pollCooldown(Duration.ofMillis(10)).stream()
                                .map(StreamItem::offset)
                                .toList());
        for (int i = 0; i < 20; i++) {
            streams.publish("c1", "t", i);
            Thread.sleep(5);
        }
        streams.close("c1");

        assertThat(received.get(10, TimeUnit.SECONDS)).hasSize(20).isSorted();
    }

    @Test
    void reopenedStreamKeepsSubscriptionsGoing() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        streams.close("c1");
        assertThat(streams.poll("c1", 0, null, SHORT).closed()).isTrue();
        streams.reopen("c1");
        assertThat(streams.isClosed("c1")).isFalse();
        assertThat(streams.poll("c1", 0, null, SHORT).closed()).isFalse();
    }

    @Test
    void bufferedEventsAppearOnlyWhenFlushed() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        try (StreamPublisher pub =
                streams.publisher("c1", PublisherOptions.DEFAULT.withBatchInterval(Duration.ofHours(1)))) {
            pub.publish("t", 1);
            pub.publish("t", 2);
            assertThat(streams.headOffset("c1")).isZero();
            pub.flush();
            assertThat(streams.headOffset("c1")).isEqualTo(2);
            pub.publish("t", 3);
        }
        assertThat(streams.headOffset("c1")).isEqualTo(3);
    }

    @Test
    void batchIntervalAndForceFlushWriteInTheBackground() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        try (StreamPublisher pub =
                streams.publisher("c1", PublisherOptions.DEFAULT.withBatchInterval(Duration.ofMillis(100)))) {
            pub.publish("t", 1);
            assertThat(streams.poll("c1", 0, null, Duration.ofSeconds(5)).items()).hasSize(1);
        }
        try (StreamPublisher pub =
                streams.publisher("c2", PublisherOptions.DEFAULT.withBatchInterval(Duration.ofHours(1)))) {
            pub.publish("t", 1, true);
            assertThat(streams.poll("c2", 0, null, Duration.ofSeconds(5)).items()).hasSize(1);
        }
    }

    @Test
    void maxBatchSizeSplitsBatches() {
        CountingStore store = new CountingStore();
        WorkflowStreams streams = hub(store);
        try (StreamPublisher pub =
                streams.publisher(
                        "c1",
                        PublisherOptions.DEFAULT
                                .withBatchInterval(Duration.ofHours(1))
                                .withMaxBatchSize(3))) {
            for (int i = 0; i < 7; i++) {
                pub.publish("t", i);
            }
            pub.flush();
        }
        assertThat(streams.headOffset("c1")).isEqualTo(7);
        assertThat(store.writes.get()).isEqualTo(3); // 3 + 3 + 1
    }

    @Test
    void aBatchIsWrittenOnceEvenIfDeliveredTwice() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        List<Pending> batch = List.of(new Pending("t", JsonNodeFactory.instance.stringNode("x")));

        assertThat(streams.append("c1", "pub-1", 1, batch)).isTrue();
        assertThat(streams.append("c1", "pub-1", 1, batch)).isFalse();
        assertThat(streams.append("c1", "pub-1", 2, batch)).isTrue();
        assertThat(streams.append("c1", "pub-2", 1, batch)).isTrue();

        assertThat(streams.headOffset("c1")).isEqualTo(3);
    }

    @Test
    void deduplicationSurvivesARestartThroughJson() throws Exception {
        Map<Serializable, String> rows = new ConcurrentHashMap<>();
        List<Pending> batch = List.of(new Pending("t", JsonNodeFactory.instance.stringNode("x")));
        hub(new JsonDao(rows)).append("c1", "pub-1", 1, batch);

        hub(new JsonDao(rows)).publish("c1", PROGRESS, new Progress(42));

        WorkflowStreams restarted = hub(new JsonDao(rows));
        assertThat(restarted.append("c1", "pub-1", 1, batch)).isFalse();
        assertThat(PROGRESS.decode(restarted.poll("c1", 1, null, SHORT).items().getFirst()))
                .isEqualTo(new Progress(42));
        PollResult r = restarted.poll("c1", 0, List.of("t"), SHORT);
        assertThat(r.items()).singleElement().satisfies(i -> {
            assertThat(i.topic()).isEqualTo("t");
            assertThat(i.data().asString()).isEqualTo("x");
        });
    }

    @Test
    void publisherDedupStateIsPrunedAfterTheTtl() {
        MutableClock clock = new MutableClock();
        WorkflowStreams streams =
                new WorkflowStreams(
                        new MemoryDao(),
                        StreamOptions.DEFAULT.withPublisherTtl(Duration.ofMinutes(15)),
                        clock);
        hubs.add(streams);
        List<Pending> batch = List.of(new Pending("t", JsonNodeFactory.instance.stringNode("x")));
        streams.append("c1", "old", 5, batch);
        clock.advance(Duration.ofMinutes(16));
        streams.append("c1", "other", 1, batch); // prunes "old"

        assertThat(streams.append("c1", "old", 5, batch)).isTrue();
    }

    @Test
    void failedBatchesAreRetriedWithTheSameSequenceAndLandOnce() {
        FlakyStore store = new FlakyStore(2);
        WorkflowStreams streams = hub(store);
        try (StreamPublisher pub =
                streams.publisher("c1", PublisherOptions.DEFAULT.withBatchInterval(Duration.ofHours(1)))) {
            pub.publish("t", "a");
            pub.publish("t", "b");
            pub.flush();
        }
        assertThat(streams.headOffset("c1")).isEqualTo(2);
        assertThat(store.failures.get()).isEqualTo(2);
    }

    @Test
    void aBatchStillFailingAfterTheRetryWindowIsDroppedAndReported() {
        FlakyStore store = new FlakyStore(Integer.MAX_VALUE);
        WorkflowStreams streams = hub(store);
        StreamPublisher pub =
                streams.publisher(
                        "c1",
                        PublisherOptions.DEFAULT
                                .withBatchInterval(Duration.ofHours(1))
                                .withMaxRetryDuration(Duration.ofMillis(300)));
        pub.publish("t", "lost");

        assertThatThrownBy(pub::flush)
                .isInstanceOf(StreamPublishException.class)
                .hasMessageContaining("Dropped batch 1");
        store.failuresLeft.set(0);
        pub.publish("t", "kept");
        pub.close();
        assertThat(streams.headOffset("c1")).isEqualTo(1);
    }

    @Test
    void retryWindowMustBeShorterThanPublisherTtl() {
        WorkflowStreams streams =
                hub(new MemoryDao(), StreamOptions.DEFAULT.withPublisherTtl(Duration.ofMinutes(5)));
        assertThatThrownBy(() -> streams.publisher("c1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxRetryDuration");
    }

    @Test
    void truncationMovesLaggingSubscribersToTheNewBase() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao());
        for (int i = 0; i < 10; i++) {
            streams.publish("c1", "t", i);
        }
        streams.truncate("c1", 6);

        assertThat(streams.baseOffset("c1")).isEqualTo(6);
        PollResult r = streams.poll("c1", 2, null, SHORT);
        assertThat(r.truncated()).isTrue();
        assertThat(r.items()).extracting(StreamItem::offset).containsExactly(6L, 7L, 8L, 9L);
        streams.publish("c1", "t", 10);
        assertThat(streams.headOffset("c1")).isEqualTo(11);
    }

    @Test
    void pollResponsesAreCappedBySizeButAlwaysReturnOneItem() throws Exception {
        WorkflowStreams streams = hub(new MemoryDao(), StreamOptions.DEFAULT.withMaxPollBytes(200));
        String big = "x".repeat(150);
        streams.publish("c1", "t", big);
        streams.publish("c1", "t", big);
        streams.publish("c1", "t", "x".repeat(500));

        PollResult first = streams.poll("c1", 0, null, SHORT);
        assertThat(first.items()).hasSize(1);
        assertThat(first.capped()).isTrue();
        PollResult second = streams.poll("c1", first.nextOffset(), null, SHORT);
        assertThat(second.items()).extracting(StreamItem::offset).containsExactly(1L);
        PollResult third = streams.poll("c1", second.nextOffset(), null, SHORT);
        assertThat(third.items()).extracting(StreamItem::offset).containsExactly(2L);
        assertThat(third.capped()).isFalse();
    }

    private static PollResult pollQuietly(
            WorkflowStreams streams, String caseId, long from, Duration timeout) {
        try {
            return streams.poll(caseId, from, null, timeout);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Counts writes. */
    static class CountingStore extends MemoryDao {
        final AtomicInteger writes = new AtomicInteger();

        @Override
        public void saveOrUpdate(Serializable id, Object object) {
            writes.incrementAndGet();
            super.saveOrUpdate(id, object);
        }
    }

    /** Fails the first {@code n} writes. Stores JSON so a failed write leaves nothing behind. */
    static class FlakyStore implements WorkflowStore {
        final AtomicInteger failuresLeft;
        final AtomicInteger failures = new AtomicInteger();
        final JsonDao delegate = new JsonDao(new ConcurrentHashMap<>());

        FlakyStore(int n) {
            failuresLeft = new AtomicInteger(n);
        }

        @Override
        public <T> T get(Class<T> type, Serializable key) {
            return delegate.get(type, key);
        }

        @Override
        public void saveOrUpdate(Serializable key, Object value) {
            if (failuresLeft.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                failures.incrementAndGet();
                throw new IllegalStateException("store down");
            }
            delegate.saveOrUpdate(key, value);
        }

        @Override
        public long incrCounter(String key) {
            return delegate.incrCounter(key);
        }
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
