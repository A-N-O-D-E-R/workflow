# Workflow Streams

A workflow stream is a durable, offset-addressed event log attached to a case. Tasks, the engine
and outside code publish events to topics on it; subscribers follow it by case id, optionally
filtered by topic, and can disconnect and resume from the offset they saved.

Use it when something outside the engine has to follow a case as it runs: a UI showing an agent's
output, the status of an order pipeline, intermediate results of a data job. It targets modest
fan-out (tens of publishers and subscribers per case) and UI-level latency, not real-time media.

The model follows [Temporal's Workflow Streams](https://docs.temporal.io/workflow-streams), adapted
to an embedded engine: the log is kept in your `WorkflowStore` instead of workflow history, and
subscribers long-poll the hub instead of sending Updates.

## Setup

```java
WorkflowStore store = ...;
WorkflowStreams streams = new WorkflowStreams(store,
        StreamOptions.DEFAULT.withLifecycleEvents(true));   // optional engine events

RuntimeService rts = WorkflowService.instance()
        .getRunTimeService(store, factory, handler, slaQm)
        .setStreams(streams);
```

Use one `WorkflowStreams` per store for the life of the application and `close()` it on shutdown.

## Publishing

**From a task or route.** With `setStreams`, every `WorkflowContext` handed to your component
factory carries the case stream:

```java
static final Topic<Progress> PROGRESS = Topic.of("progress", Progress.class);

public Object getObject(WorkflowContext ctx) {
    return (InvokableTask) () -> {
        ctx.getStream().publish(PROGRESS, new Progress(50));          // appended at once
        try (StreamPublisher tokens = ctx.getStream().publisher()) {  // buffered
            for (String token : llm.stream(prompt)) {
                tokens.publish("tokens", token);
            }
        }
        return new TaskResponse(StepResponseType.OK_PROCEED, "", "");
    };
}
```

**From anywhere else** (HTTP handlers, other cases, scripts): `streams.publish(caseId, topic, data)`
or `streams.publisher(caseId)`.

Payloads are converted to JSON with Jackson. A `Topic<T>` binds a name to a type so publish and
subscribe sites share it; plain string topic names work too. Topics need no declaration.

### Buffered publishers

`StreamPublisher` collects events in memory and writes them as one batch:

- every `batchInterval` (default 2 s; ~200 ms feels live for token streams),
- when `maxBatchSize` events are buffered (default unbounded),
- on `publish(topic, data, true)` (force-flush: written right away in the background),
- on `flush()` (waits) and `close()`.

Each publisher has a unique id and numbers its batches. A batch that fails to write is retried with
the same number, so it lands once. After `maxRetryDuration` (default 10 min) the batch is dropped and
the next `publish`, `flush` or `close` throws `StreamPublishException`. `maxRetryDuration` must be
shorter than `StreamOptions.publisherTtl` (default 15 min), how long the stream remembers a
publisher's last batch number.

Events still in a buffer are lost if the process dies. A new publisher (for example in a task the
engine runs again after an error pend) has a new id, so subscribers see the output of every attempt;
publish a marker event at the start of a retry if consumers must discard earlier partial output.

## Subscribing

```java
long saved = loadOffset();                       // 0 the first time
try (StreamSubscription sub = streams.subscribe(caseId)
        .fromOffset(saved)
        .topics(PROGRESS)                        // optional filter
        .pollTimeout(Duration.ofSeconds(30))
        .pollCooldown(Duration.ofMillis(100))) {
    for (StreamItem item : sub) {
        render(PROGRESS.decode(item));
        saveOffset(sub.offset());                // resume point
    }
}
```

Iteration blocks while nothing is new and ends when the stream is **closed** and fully read. A
subscriber that crashes between handling an item and saving its offset handles that item again on
resume.

For a stateless bridge (an SSE endpoint, a forwarding job) use `poll` directly: it returns the events
past an offset (waiting up to a timeout), the offset to continue from, and whether the end of a
closed stream was reached.

```java
PollResult r = streams.poll(caseId, lastEventId, List.of("progress"), Duration.ofSeconds(25));
```

Responses are capped at about `maxPollBytes` (default 1 MB; `capped()` tells more is waiting). A
single larger item is still returned alone; keep large payloads elsewhere and publish references.

## End of stream

`streams.close(caseId)` marks the end. A `RuntimeService` with `setStreams` closes the stream when the
case completes and reopens it when the case is reopened, so subscriptions end on their own. The log
stays in the store, so a subscriber attaching later still reads everything that is retained.

## Lifecycle events

With `StreamOptions.withLifecycleEvents(true)` the engine publishes `LifecycleEvent`s to the
`workflow` topic (`WorkflowStreams.LIFECYCLE`): `CASE_STARTED`, `CASE_RESUMED`, `CASE_PENDED` (with the
work basket), `CASE_COMPLETED`, `CASE_REOPENED`, `TICKET_RAISED`, `PERSISTED`, and `STEP_STARTED` /
`STEP_COMPLETED` (with the response type) for each task and route, including each parallel branch.
Publishing failures are logged and never stop the case.

## Delivery guarantees

- **Offsets are stable.** An event at offset N stays at N for every reader.
- **Per-publisher order.** Events of one publisher (or one thread publishing directly) keep their
  order; concurrent publishers interleave in the order their writes reach the hub.
- **Batches land once**, through the (publisher id, batch number) check, also across restarts.

## Log growth and storage

The stream of a case is stored under `workflow_stream` + separator + case id as a `StreamState`;
text stores convert it with `WorkflowJson` like the other engine values. Every append rewrites the
retained log, so drop what subscribers no longer need:

```java
streams.truncate(caseId, offsetEveryoneHasRead);
```

A subscriber whose offset falls below the new base continues from the base, and its poll reports
`truncated()`.

## Several JVMs

Appends and polls of a case are serialized inside a `WorkflowStreams` instance, and polls waiting in
that JVM wake as soon as an event is appended there. Several JVMs may share a store: their waiting
polls re-read it every `storeRecheckInterval` (default 1 s). The `WorkflowStore` interface has no
compare-and-set, so only one JVM at a time should append to a given case's stream (typically the one
running the case).

## Options

| Setting | Where | Default |
| --- | --- | --- |
| `publisherTtl` | `StreamOptions` | 15 min |
| `maxPollBytes` | `StreamOptions` | 1 MB |
| `storeRecheckInterval` | `StreamOptions` | 1 s |
| `lifecycleEvents` | `StreamOptions` | off |
| `batchInterval` | `PublisherOptions` | 2 s |
| `maxBatchSize` | `PublisherOptions` | unbounded |
| `maxRetryDuration` | `PublisherOptions` | 10 min |
| `pollTimeout` | `StreamSubscription` | 30 s |
| `pollCooldown` | `StreamSubscription` | 100 ms |
