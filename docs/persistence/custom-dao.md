# Custom DAO Implementation Guide

## Overview

Simple Workflow supports pluggable persistence through the `WorkflowStore` interface. This allows you to implement custom storage backends (RDBMS, NoSQL, file systems, cloud storage, etc.) to fit your application's needs.

## Table of Contents
- [Interface Overview](#interface-overview)
- [Implementation Patterns](#implementation-patterns)
- [File-Based Implementation](#file-based-implementation)
- [RDBMS Implementation](#rdbms-implementation)
- [NoSQL Implementation](#nosql-implementation)
- [Cloud Storage Implementation](#cloud-storage-implementation)
- [Testing Your DAO](#testing-your-dao)
- [Best Practices](#best-practices)
- [Performance Considerations](#performance-considerations)

## Interface Overview

### WorkflowStore Interface

```java
package com.anode.workflow.storage;

public interface WorkflowStore {
    // Returns the value stored under key, or null if there is none.
    // Object.class asks for whatever was stored.
    <T> T get(Class<T> type, Serializable key);
    
    // Stores value under key, replacing any previous value
    void saveOrUpdate(Serializable key, Object value);
    
    // Increments the counter named key and returns its new value
    // (orders the audit-log entries of a case)
    long incrCounter(String key);
}
```

That is the whole contract: no delete, query, batch or locking methods. Concurrent operations on
the same case id must be serialized by the caller.

### Data Types Stored

Workflow persists these types of objects:

| Type | Class | Key Format | Example Key |
|------|-------|------------|-------------|
| Workflow Definition | `WorkflowDefinition` | `journey-{caseId}` | `journey-order-123` |
| Workflow Info | `WorkflowInfo` | `workflow_process_info-{caseId}` | `workflow_process_info-order-123` |
| SLA Configuration | `List<Milestone>` | `journey_sla-{caseId}` | `journey_sla-order-123` |
| Audit Log | `String` (JSON) | `audit_log-{caseId}_{seq}_{step}` | `audit_log-order-123_00001_step_2` |

**Note**: The separator character (`-` in examples above) is configurable via `WorkflowService.init()`.

## Implementation Patterns

### Pattern 1: Document-Based Storage

Store objects as JSON documents. `WorkflowJson` converts the four kinds of values the engine
stores to and from JSON text:

```java
public class DocumentBasedDAO implements WorkflowStore {
    
    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        // Convert object to JSON
        String json = WorkflowJson.write(object);
        
        // Store in your backend
        storage.put(id.toString(), json);
    }
    
    @Override
    public <T> T get(Class<T> objectClass, Serializable id) {
        // Retrieve JSON
        String json = storage.get(id.toString());
        if (json == null) return null;
        // Deserialize to object
        return WorkflowJson.read(json, objectClass);
    }
    
    @Override
    public long incrCounter(String key) {
        return counters.merge(key, 1L, Long::sum);
    }
}
```

### Pattern 2: Relational Mapping

Map workflow entities to database tables:

```java
public class JpaDAO implements WorkflowStore {
    
    @PersistenceContext
    private EntityManager entityManager;
    
    @Override
    @Transactional
    public void saveOrUpdate(Serializable id, Object object) {
        // Workflow objects are already JPA entities
        entityManager.merge(object);
    }
    
    @Override
    @Transactional(readOnly = true)
    public <T> T get(Class<T> objectClass, Serializable id) {
        return entityManager.find(objectClass, id);
    }
    
    // incrCounter: see the PostgreSQL example below
}
```

### Pattern 3: Hybrid Approach

Combine document and relational storage:

```java
public class HybridDAO implements WorkflowStore {
    
    private DocumentStore documentStore; // For workflow definitions
    private RelationalDB relationalDB;   // For structured queries
    
    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        if (object instanceof WorkflowDefinition) {
            // Store as document
            documentStore.put(id, WorkflowJson.write(object));
        } else if (object instanceof WorkflowInfo) {
            // Store in both for querying
            documentStore.put(id, WorkflowJson.write(object));
            relationalDB.saveMetadata(id, object);
        } else {
            documentStore.put(id, WorkflowJson.write(object));
        }
    }
    
    // get / incrCounter omitted
}
```

## File-Based Implementation

The built-in `FileDao` implementation provides a reference:

### Directory Structure

```
workflow-data/
├── journey-order-123.json              # Workflow definition
├── workflow_process_info-order-123.json # Workflow state
├── journey_sla-order-123.json          # SLA config
├── audit_log-order-123_00001_step_1.json
├── audit_log-order-123_00002_step_2.json
└── counters.json                       # Counter storage
```

### Key Implementation Details

```java
public class FileDao implements WorkflowStore {
    
    private final String storageDir;
    
    public FileDao(String storageDir) {
        this.storageDir = storageDir;
        createDirectoryIfNeeded();
    }
    
    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        File file = new File(storageDir, id.toString() + ".json");
        
        try {
            // Convert to JSON
            String json = WorkflowJson.write(object);
            
            // Write atomically
            File tempFile = new File(file.getAbsolutePath() + ".tmp");
            Files.write(tempFile.toPath(), json.getBytes(StandardCharsets.UTF_8));
            
            // Atomic rename
            Files.move(tempFile.toPath(), file.toPath(), 
                      StandardCopyOption.REPLACE_EXISTING,
                      StandardCopyOption.ATOMIC_MOVE);
                      
        } catch (IOException e) {
            throw new RuntimeException("Failed to save " + id, e);
        }
    }
    
    @Override
    public <T> T get(Class<T> objectClass, Serializable id) {
        File file = new File(storageDir, id.toString() + ".json");
        
        if (!file.exists()) {
            return null;
        }
        
        try {
            String json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            return WorkflowJson.read(json, objectClass);
            
        } catch (IOException e) {
            throw new RuntimeException("Failed to read " + id, e);
        }
    }
    
    @Override
    public synchronized long incrCounter(String counterName) {
        File counterFile = new File(storageDir, "counters.json");
        Map<String, Long> counters = loadCounters(counterFile);
        
        Long current = counters.getOrDefault(counterName, 0L);
        Long next = current + 1;
        counters.put(counterName, next);
        
        saveCounters(counterFile, counters);
        return next;
    }
}
```

### Pros and Cons

**Pros**:
- Simple to understand and debug
- No database setup required
- Human-readable JSON files
- Easy backup (copy directory)

**Cons**:
- Not suitable for high concurrency
- No transactional guarantees
- Limited query capabilities
- File system I/O overhead

## RDBMS Implementation

### Using JPA/Hibernate

The provided `PostgresCommonDAO` shows how to implement with JPA:

```java
public class PostgresCommonDAO implements WorkflowStore {
    
    @PersistenceContext
    private EntityManager entityManager;
    
    @Override
    @Transactional
    public void saveOrUpdate(Serializable id, Object object) {
        if (entityManager.contains(object)) {
            entityManager.merge(object);
        } else {
            Object existing = entityManager.find(object.getClass(), id);
            if (existing != null) {
                entityManager.merge(object);
            } else {
                entityManager.persist(object);
            }
        }
        entityManager.flush(); // Ensure immediate persistence for crash recovery
    }
    
    @Override
    @Transactional(readOnly = true)
    public <T> T get(Class<T> objectClass, Serializable id) {
        return entityManager.find(objectClass, id);
    }
    
    @Override
    @Transactional
    public long incrCounter(String counterName) {
        // Use database sequence or dedicated counter table
        String sql = "INSERT INTO workflow_counters (name, value) " +
                     "VALUES (:name, 1) " +
                     "ON CONFLICT (name) DO UPDATE " +
                     "SET value = workflow_counters.value + 1 " +
                     "RETURNING value";
        
        Query query = entityManager.createNativeQuery(sql);
        query.setParameter("name", counterName);
        
        return ((Number) query.getSingleResult()).longValue();
    }
}
```

### Database Schema

```sql
-- Counter table
CREATE TABLE workflow_counters (
    name VARCHAR(100) PRIMARY KEY,
    value BIGINT NOT NULL DEFAULT 0
);

-- Workflow entities use JPA annotations
-- The entity classes already have @Entity, @Table, etc.
```

### Configuration

```java
// persistence.xml
<persistence-unit name="workflow">
    <class>com.anode.workflow.entities.WorkflowDefinition</class>
    <class>com.anode.workflow.entities.WorkflowInfo</class>
    <class>com.anode.workflow.entities.ExecPath</class>
    <!-- ... other entities ... -->
    
    <properties>
        <property name="hibernate.dialect" value="org.hibernate.dialect.PostgreSQLDialect"/>
        <property name="hibernate.hbm2ddl.auto" value="update"/>
        <property name="hibernate.show_sql" value="false"/>
    </properties>
</persistence-unit>
```

### Pros and Cons

**Pros**:
- ACID transactions
- Efficient querying
- Concurrent access support
- Battle-tested reliability
- Backup/restore tools

**Cons**:
- Requires database setup
- More complex configuration
- Schema management needed
- Potential performance overhead for simple cases

## NoSQL Implementation

### MongoDB Example

```java
public class MongoDAO implements WorkflowStore {
    
    private final MongoDatabase database;
    private final String collectionName = "workflow_objects";
    
    public MongoDAO(MongoClient client, String dbName) {
        this.database = client.getDatabase(dbName);
    }
    
    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        MongoCollection<Document> collection = database.getCollection(collectionName);
        
        // Store the JSON form of the object
        Document doc = new Document()
            .append("_id", id.toString())
            .append("_type", WorkflowJson.kindOf(object).name())
            .append("_data", WorkflowJson.write(object));
        
        collection.replaceOne(
            Filters.eq("_id", id.toString()),
            doc,
            new ReplaceOptions().upsert(true)
        );
    }
    
    @Override
    public <T> T get(Class<T> objectClass, Serializable id) {
        MongoCollection<Document> collection = database.getCollection(collectionName);
        
        Document doc = collection.find(Filters.eq("_id", id.toString())).first();
        if (doc == null) {
            return null;
        }
        
        return WorkflowJson.read(doc.getString("_data"), objectClass);
    }
    
    @Override
    public synchronized long incrCounter(String counterName) {
        MongoCollection<Document> collection = database.getCollection("counters");
        
        Document result = collection.findOneAndUpdate(
            Filters.eq("_id", counterName),
            new Document("$inc", new Document("value", 1L)),
            new FindOneAndUpdateOptions()
                .upsert(true)
                .returnDocument(ReturnDocument.AFTER)
        );
        
        return result.getLong("value");
    }
}
```

### Indexes

```javascript
// Create indexes for efficient queries
db.workflow_objects.createIndex({ "_id": 1 });
db.workflow_objects.createIndex({ "_type": 1 });
db.counters.createIndex({ "_id": 1 });
```

### Pros and Cons

**Pros**:
- Flexible schema
- Horizontal scalability
- Good for document-heavy workflows
- Fast reads/writes

**Cons**:
- Eventual consistency (in some setups)
- Limited transaction support (varies by DB)
- Locking challenges
- Query complexity for relational patterns

## Cloud Storage Implementation

### AWS DynamoDB Example

```java
public class DynamoDBDAO implements WorkflowStore {
    
    private final DynamoDbClient dynamoDb;
    private final String tableName = "workflow_objects";
    
    public DynamoDBDAO(DynamoDbClient dynamoDb) {
        this.dynamoDb = dynamoDb;
    }
    
    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        // DynamoDB put is always upsert
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s(id.toString()).build());
        item.put("type", AttributeValue.builder().s(WorkflowJson.kindOf(object).name()).build());
        item.put("data", AttributeValue.builder().s(WorkflowJson.write(object)).build());
        item.put("timestamp", AttributeValue.builder().n(String.valueOf(System.currentTimeMillis())).build());
        
        PutItemRequest request = PutItemRequest.builder()
            .tableName(tableName)
            .item(item)
            .build();
        
        dynamoDb.putItem(request);
    }
    
    @Override
    public <T> T get(Class<T> objectClass, Serializable id) {
        GetItemRequest request = GetItemRequest.builder()
            .tableName(tableName)
            .key(Map.of("id", AttributeValue.builder().s(id.toString()).build()))
            .build();
        
        GetItemResponse response = dynamoDb.getItem(request);
        
        if (!response.hasItem()) {
            return null;
        }
        
        String json = response.item().get("data").s();
        return WorkflowJson.read(json, objectClass);
    }
    
    @Override
    public synchronized long incrCounter(String counterName) {
        UpdateItemRequest request = UpdateItemRequest.builder()
            .tableName("workflow_counters")
            .key(Map.of("name", AttributeValue.builder().s(counterName).build()))
            .updateExpression("ADD #val :inc")
            .expressionAttributeNames(Map.of("#val", "value"))
            .expressionAttributeValues(Map.of(
                ":inc", AttributeValue.builder().n("1").build()
            ))
            .returnValues(ReturnValue.UPDATED_NEW)
            .build();
        
        UpdateItemResponse response = dynamoDb.updateItem(request);
        return Long.parseLong(response.attributes().get("value").n());
    }
}
```

### Table Schema

```json
{
  "TableName": "workflow_objects",
  "KeySchema": [
    { "AttributeName": "id", "KeyType": "HASH" }
  ],
  "AttributeDefinitions": [
    { "AttributeName": "id", "AttributeType": "S" },
    { "AttributeName": "type", "AttributeType": "S" }
  ],
  "GlobalSecondaryIndexes": [
    {
      "IndexName": "type-index",
      "KeySchema": [
        { "AttributeName": "type", "KeyType": "HASH" }
      ],
      "Projection": { "ProjectionType": "ALL" }
    }
  ]
}
```

## Testing Your DAO

### Unit Tests

```java
@Test
public void testSaveAndGet() {
    WorkflowStore dao = new YourCustomDAO();
    
    // Create test workflow info
    WorkflowInfo info = new WorkflowInfo();
    info.setCaseId("test-123");
    info.setIsComplete(false);
    
    String id = "workflow_process_info-test-123";
    
    // Save
    dao.saveOrUpdate(id, info);
    
    // Retrieve
    WorkflowInfo retrieved = dao.get(WorkflowInfo.class, id);
    
    assertNotNull(retrieved);
    assertEquals("test-123", retrieved.getCaseId());
    assertFalse(retrieved.getIsComplete());
}

@Test
public void testSaveOrUpdate() {
    WorkflowStore dao = new YourCustomDAO();
    String id = "workflow_process_info-test-456";
    
    // First save
    WorkflowInfo info1 = new WorkflowInfo();
    info1.setCaseId("test-456");
    info1.setIsComplete(false);
    dao.saveOrUpdate(id, info1);
    
    // Update
    WorkflowInfo info2 = new WorkflowInfo();
    info2.setCaseId("test-456");
    info2.setIsComplete(true);
    dao.saveOrUpdate(id, info2);
    
    // Verify update
    WorkflowInfo retrieved = dao.get(WorkflowInfo.class, id);
    assertTrue(retrieved.getIsComplete());
}

@Test
public void testCounterIncrement() {
    WorkflowStore dao = new YourCustomDAO();
    
    long val1 = dao.incrCounter("test_counter");
    long val2 = dao.incrCounter("test_counter");
    long val3 = dao.incrCounter("test_counter");
    
    assertEquals(val1 + 1, val2);
    assertEquals(val2 + 1, val3);
}

@Test
public void testConcurrentAccess() throws InterruptedException {
    WorkflowStore dao = new YourCustomDAO();
    int threadCount = 10;
    CountDownLatch latch = new CountDownLatch(threadCount);
    
    for (int i = 0; i < threadCount; i++) {
        final int index = i;
        new Thread(() -> {
            try {
                WorkflowInfo info = new WorkflowInfo();
                info.setCaseId("concurrent-" + index);
                dao.saveOrUpdate("workflow_process_info-concurrent-" + index, info);
            } finally {
                latch.countDown();
            }
        }).start();
    }
    
    latch.await(10, TimeUnit.SECONDS);
    
    // Verify all saves succeeded
    for (int i = 0; i < threadCount; i++) {
        WorkflowInfo retrieved = dao.get(
            WorkflowInfo.class,
            "workflow_process_info-concurrent-" + i
        );
        assertNotNull(retrieved);
    }
}
```

### Integration Tests

```java
@Test
public void testWithActualWorkflow() {
    // Initialize workflow with custom DAO
    WorkflowService.init(10, 30000, "-");
    YourCustomDAO dao = new YourCustomDAO();
    
    WorkflowComponantFactory factory = new TestComponentFactory();
    EventHandler handler = new TestEventHandler();
    
    RuntimeService rts = WorkflowService.instance()
        .getRunTimeService(dao, factory, handler, null);
    
    // Load workflow definition
    String json = loadTestWorkflow();
    
    // Start case
    rts.startCase("integration-test-1", json, null, null);
    
    // Verify workflow info persisted
    WorkflowInfo info = dao.get(
        WorkflowInfo.class,
        "workflow_process_info-integration-test-1"
    );
    
    assertNotNull(info);
    assertEquals("integration-test-1", info.getCaseId());
}

@Test
public void testCrashRecovery() {
    YourCustomDAO dao = new YourCustomDAO();
    
    // Start workflow
    RuntimeService rts = createRuntimeService(dao);
    rts.startCase("crash-test-1", workflowJson, null, null);
    
    // Simulate crash - don't complete workflow
    // Just abandon the runtime service
    
    // Create new runtime service (simulating restart)
    RuntimeService newRts = createRuntimeService(dao);
    
    // Resume should work
    newRts.resumeCase("crash-test-1");
    
    // Verify recovery
    WorkflowInfo info = dao.get(
        WorkflowInfo.class,
        "workflow_process_info-crash-test-1"
    );
    assertNotNull(info);
}
```

## Best Practices

### 1. Atomic Writes

```java
// ✅ Good: Atomic write
public void saveOrUpdate(Serializable id, Object object) {
    File temp = new File(path + ".tmp");
    writeToFile(temp, object);
    Files.move(temp.toPath(), new File(path).toPath(), ATOMIC_MOVE);
}

// ❌ Bad: Non-atomic write
public void saveOrUpdate(Serializable id, Object object) {
    File file = new File(path);
    writeToFile(file, object); // Can be corrupted if crash happens during write
}
```

### 2. Handle Serialization Errors

```java
@Override
public void saveOrUpdate(Serializable id, Object object) {
    try {
        String json = WorkflowJson.write(object);
        storage.put(id.toString(), json);
    } catch (IllegalStateException e) {
        throw new WorkflowRuntimeException(
            "Cannot serialize object with id: " + id,
            e
        );
    }
}
```

### 3. Serialize Operations on the Same Case

`WorkflowStore` has no locking method. Concurrent operations on the **same** case id must be
serialized by the caller (e.g. a database row lock or a distributed lock):

```java
Lock lock = lockService.acquire(caseId);
try {
    rts.resumeCase(caseId);
} finally {
    lock.release();
}
```

### 4. Optimize for Workflow Access Patterns

```java
// Workflow primarily does:
// 1. Get workflow info by case ID (frequent)
// 2. Get workflow definition by case ID (frequent)
// 3. Increment the audit-log counter (every step)

// Optimize for #1 and #2
@Override
public <T> T get(Class<T> objectClass, Serializable id) {
    // Use cache for frequent reads
    String cacheKey = objectClass.getName() + ":" + id;
    T cached = cache.get(cacheKey);
    if (cached != null) {
        return cached;
    }
    
    T object = readFromStorage(objectClass, id);
    cache.put(cacheKey, object);
    return object;
}
```

### 5. Flush Immediately for Crash Recovery

```java
@Override
@Transactional
public void saveOrUpdate(Serializable id, Object object) {
    entityManager.merge(object);
    entityManager.flush(); // Critical for crash recovery!
}
```

### 6. Version Your Data Format

```java
// Include version in saved data
class SerializedData {
    String version = "1.0";
    Object data;
}

// Handle migrations
@Override
public <T> T get(Class<T> objectClass, Serializable id) {
    SerializedData serialized = readFromStorage(id);
    
    if ("1.0".equals(serialized.version)) {
        return deserializeV1(serialized.data, objectClass);
    } else if ("2.0".equals(serialized.version)) {
        return deserializeV2(serialized.data, objectClass);
    }
    
    throw new IllegalStateException("Unknown version: " + serialized.version);
}
```

## Performance Considerations

### Benchmark Your Implementation

```java
public class DAOBenchmark {
    
    @Test
    public void benchmarkSave() {
        WorkflowStore dao = new YourCustomDAO();
        int iterations = 1000;
        
        long start = System.currentTimeMillis();
        
        for (int i = 0; i < iterations; i++) {
            WorkflowInfo info = createTestWorkflowInfo(i);
            dao.saveOrUpdate("workflow_process_info-bench-" + i, info);
        }
        
        long duration = System.currentTimeMillis() - start;
        double opsPerSecond = (iterations * 1000.0) / duration;
        
        System.out.printf("Save: %.2f ops/sec%n", opsPerSecond);
    }
    
    @Test
    public void benchmarkGet() {
        // Similar benchmark for get operations
    }
}
```

### Expected Performance Targets

| Operation | Target | Notes |
|-----------|--------|-------|
| Save | > 100/sec | For aggressive persistence mode |
| Get | > 500/sec | Frequent during workflow execution |
| SaveOrUpdate | > 100/sec | Similar to save |
| Counter Increment | > 1000/sec | Used for audit log sequencing |

### Optimization Techniques

```java
// 1. Connection pooling
HikariConfig config = new HikariConfig();
config.setMaximumPoolSize(20);
config.setMinimumIdle(5);
DataSource dataSource = new HikariDataSource(config);

// 2. Async writes (if appropriate)
private ExecutorService asyncWriter = Executors.newSingleThreadExecutor();

@Override
public void saveOrUpdate(Serializable id, Object object) {
    // Synchronous for crash recovery
    if (isWorkflowInfo(object)) {
        saveSync(id, object);
    } else {
        // Async for audit logs
        asyncWriter.submit(() -> saveSync(id, object));
    }
}
```

## Related Documentation

- [Crash Recovery](./crash-recovery.md)
- [PostgreSQL Setup](./postgres-setup.md)
- [Performance Tuning](../operations/performance.md)

## FAQ

**Q: Can I use multiple DAOs in the same application?**  
A: No, workflow uses a single DAO instance per RuntimeService.

**Q: Does my DAO need to support transactions?**  
A: Not required, but recommended for ACID guarantees.

**Q: Can I change DAO implementations after deployment?**  
A: Yes, but you need to migrate data to the new storage format.

**Q: How do I handle schema changes?**  
A: Implement versioning in your serialization/deserialization logic and provide migration paths.

**Q: Is caching safe with workflow?**  
A: Be careful with caching workflow info - it changes frequently. Cache only workflow definitions (immutable).

**Q: What happens if DAO operations fail?**  
A: Workflow throws `WorkflowRuntimeException`. The operation should be retried or case should be marked for manual intervention.

**Q: Can I use read replicas?**  
A: Not for writes. Reads can use replicas if replication lag is acceptable (usually not for active workflows).

## Troubleshooting

### Issue: Data Not Persisting

**Symptoms**: Workflow state lost after restart

**Causes**:
- Forget to call `flush()` in JPA
- Not using atomic writes in file-based storage
- Transaction not committed

**Solutions**:
```java
// Ensure flush in JPA
@Override
public void saveOrUpdate(Serializable id, Object object) {
    entityManager.merge(object);
    entityManager.flush(); // Add this!
}

// Ensure commit in JDBC
@Override
public void saveOrUpdate(Serializable id, Object object) {
    // ... save logic
    connection.commit(); // Add this!
}

// Use atomic writes for files
Files.move(tempFile, targetFile, ATOMIC_MOVE);
```

### Issue: Corrupted Data After Crash

**Symptoms**: Cannot deserialize workflow info, JSON parse errors

**Causes**:
- Non-atomic writes
- Partial writes during crash
- Concurrent modifications

**Solutions**:
```java
// Use write-ahead log pattern
public void saveOrUpdate(Serializable id, Object object) {
    // 1. Write to temporary location
    File tempFile = new File(path + ".tmp");
    writeObject(tempFile, object);
    
    // 2. Fsync to ensure on disk
    FileChannel channel = new FileOutputStream(tempFile).getChannel();
    channel.force(true);
    
    // 3. Atomic rename
    Files.move(tempFile.toPath(), new File(path).toPath(), ATOMIC_MOVE);
}
```

### Issue: Poor Performance Under Load

**Symptoms**: Workflow execution slows down significantly

**Diagnosis**:
```java
// Add timing logs
@Override
public void saveOrUpdate(Serializable id, Object object) {
    long start = System.currentTimeMillis();
    try {
        actualSave(id, object);
    } finally {
        long duration = System.currentTimeMillis() - start;
        if (duration > 100) {
            log.warn("Slow save for {}: {}ms", id, duration);
        }
    }
}
```

**Solutions**:
- Add connection pooling
- Use batch operations where possible
- Add caching for read-heavy operations
- Optimize indexes in database
- Consider async writes for audit logs

### Issue: Concurrent Updates to the Same Case

**Symptoms**: Lost updates, inconsistent workflow state

**Causes**:
- Two operations on the same case id running at the same time
- `WorkflowStore` has no locking method: serializing operations on a case is the caller's job

**Solutions**:
```java
// Serialize operations per case id (e.g. a database row lock or a distributed lock)
public void resumeSafely(RuntimeService rts, String caseId) {
    RLock lock = redisson.getLock("lock:" + caseId);
    lock.lock(30, TimeUnit.SECONDS);
    try {
        rts.resumeCase(caseId);
    } finally {
        lock.unlock();
    }
}
```

## Example: Complete Redis Implementation

Here's a complete example using Redis for high-performance caching:

```java
public class RedisDAO implements WorkflowStore {
    
    private final RedissonClient redisson;
    
    public RedisDAO(String redisUrl) {
        Config config = new Config();
        config.useSingleServer().setAddress(redisUrl);
        this.redisson = Redisson.create(config);
    }
    
    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        // Redis SET is always upsert
        RBucket<String> bucket = redisson.getBucket(id.toString());
        bucket.set(WorkflowJson.write(object));
    }
    
    @Override
    public <T> T get(Class<T> objectClass, Serializable id) {
        RBucket<String> bucket = redisson.getBucket(id.toString());
        String json = bucket.get();
        
        if (json == null) {
            return null;
        }
        
        return WorkflowJson.read(json, objectClass);
    }
    
    @Override
    public long incrCounter(String counterName) {
        RAtomicLong counter = redisson.getAtomicLong("counter:" + counterName);
        return counter.incrementAndGet();
    }
    
    // Cleanup
    public void shutdown() {
        redisson.shutdown();
    }
}
```

### Using the Redis DAO

```java
// Initialize
RedisDAO dao = new RedisDAO("redis://localhost:6379");

WorkflowService.init(10, 30000, "-");
RuntimeService rts = WorkflowService.instance()
    .getRunTimeService(dao, factory, handler, null);

// Use normally
rts.startCase("test-123", workflowJson, null, null);

// Cleanup on shutdown
dao.shutdown();
```

## Migration Guide

### Migrating Between DAOs

```java
public class DAOMigration {
    
    public static void migrate(
        WorkflowStore sourceDAO,
        WorkflowStore targetDAO,
        List<String> caseIds
    ) {
        log.info("Starting migration of {} cases", caseIds.size());
        
        for (String caseId : caseIds) {
            try {
                migrateCaseData(caseId, sourceDAO, targetDAO);
                log.info("Migrated case: {}", caseId);
            } catch (Exception e) {
                log.error("Failed to migrate case {}: {}", caseId, e.getMessage());
            }
        }
        
        log.info("Migration complete");
    }
    
    private static void migrateCaseData(
        String caseId,
        WorkflowStore source,
        WorkflowStore target
    ) {
        // 1. Migrate workflow definition
        String defKey = "journey-" + caseId;
        WorkflowDefinition def = source.get(WorkflowDefinition.class, defKey);
        if (def != null) {
            target.saveOrUpdate(defKey, def);
        }
        
        // 2. Migrate workflow info
        String infoKey = "workflow_process_info-" + caseId;
        WorkflowInfo info = source.get(WorkflowInfo.class, infoKey);
        if (info != null) {
            target.saveOrUpdate(infoKey, info);
        }
        
        // 3. Migrate SLA config
        String slaKey = "journey_sla-" + caseId;
        Object sla = source.get(Object.class, slaKey);
        if (sla != null) {
            target.saveOrUpdate(slaKey, sla);
        }
        
        // 4. Migrate audit logs (optional - can be large)
        // migrateAuditLogs(caseId, source, target);
    }
    
    @SuppressWarnings("unchecked")
    private static void migrateAuditLogs(
        String caseId,
        WorkflowStore source,
        WorkflowStore target
    ) {
        // Audit logs use pattern: audit_log-{caseId}_{seq}_{step}
        // This requires listing all keys - implementation depends on DAO
        
        // Example for file-based source:
        if (source instanceof FileDao) {
            File dir = new File(((FileDao) source).getStorageDir());
            File[] files = dir.listFiles((d, name) -> 
                name.startsWith("audit_log-" + caseId)
            );
            
            if (files != null) {
                for (File file : files) {
                    String key = file.getName().replace(".json", "");
                    Object log = source.get(Object.class, key);
                    target.saveOrUpdate(key, log);
                }
            }
        }
    }
}
```

### Usage Example

```java
// Migrate from file to PostgreSQL
FileDao fileDao = new FileDao("./workflow-data");
PostgresCommonDAO postgresDao = new PostgresCommonDAO(entityManager);

List<String> caseIds = Arrays.asList("order-123", "order-456", "order-789");
DAOMigration.migrate(fileDao, postgresDao, caseIds);
```

## Summary

Implementing a custom DAO allows you to:

✅ Use your preferred storage technology  
✅ Integrate with existing infrastructure  
✅ Optimize for your specific use case  
✅ Scale according to your needs  

**Key Requirements**:
1. Implement the three `WorkflowStore` methods (`get`, `saveOrUpdate`, `incrCounter`)
2. Ensure atomic writes for crash recovery
3. Support concurrent access
4. Provide adequate performance
5. Handle serialization robustly

**Recommended Implementations by Use Case**:

| Use Case | Recommended DAO | Why |
|----------|----------------|-----|
| Getting started | FileDao | Simple, no setup |
| Production single-node | PostgreSQL + JPA | ACID, reliable |
| High throughput | Redis + PostgreSQL | Fast + durable |
| Multi-region | DynamoDB/Cosmos DB | Global distribution |
| Existing MongoDB | MongoDB DAO | Leverage existing infrastructure |
| Microservices | HTTP/REST DAO | Service-oriented |

Choose the implementation that best fits your requirements and infrastructure.
