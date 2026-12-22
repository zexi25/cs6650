# Assignment 4 Report

## Adding a Synchronous Read Path to an Asynchronous Write System

**Summary.** Assignment 3 built an asynchronous write path: review requests are published to RabbitMQ and inserted into MySQL by consumer workers. Assignment 4 adds a synchronous read path, `GET /review/{albumID}`, exercised by three query threads running concurrently with the write load. We ran a 2x2 factorial experiment (16 vs 32 consumers x GET served by a SQL aggregate vs in-memory counts). The two factors turned out to control different things: the GET path determines read latency (in-memory counts are about 9x faster: 0.41 ms vs 2.87-3.81 ms mean, 7,319 vs 786-1,045 req/s), while consumer count determines queue backlog (16 consumers cannot keep up with the 1.5k msg/s publish rate regardless of the read path; 32 can). The best configuration is 32 consumers with in-memory counts: GET mean latency 0.409 ms at 7,319 req/s, a flat queue, and unchanged write throughput (~1,990 req/s, zero failures).

## 1. Architecture

The system consists of a Java load-test client, a Go (Gin) HTTP server, RabbitMQ, and Azure MySQL.

- The client and server run on separate Azure VMs in the same region and virtual network, communicating over private IP addresses. In Assignment 3 the client ran on a laptop with roughly 144 ms round-trip time to Azure, which would mask sub-millisecond server-side effects with only three GET threads; the in-VNet client removes that distortion while avoiding CPU contention with the server VM.
- `POST /albums` is synchronous: the handler parses the multipart request and inserts the album (including the image blob) into MySQL before responding. Mean latency is about 18 ms.
- `POST /review/{likeornot}/{albumID}` is asynchronous: the handler publishes a message to RabbitMQ through a pool of 32 AMQP channels and immediately returns 201. Consumer goroutines in the same server process (one AMQP channel each, prefetch 50, manual acknowledgement) insert reviews into MySQL and then ack. A 201 therefore means "accepted", not "persisted". Mean publish latency is about 0.6 ms.
- `GET /review/{albumID}` is synchronous and bypasses RabbitMQ. In the baseline it runs one SQL query (`albums LEFT JOIN album_reviews` with conditional counts), returning `{"likes": "...", "dislikes": "..."}` as strings per the API specification. Because reviews may still be queued, GET results are eventually consistent. An existing album with no consumed reviews returns `0/0`; an unknown UUID returns 404 and a malformed ID returns 400.

## 2. Methodology

The client runs thread groups of 10 threads, staggered by 2 seconds, with either 20 or 30 groups. Each thread performs 100 iterations; each iteration creates one album and posts two likes and one dislike. Album IDs from the first thread group are collected, and once that group finishes, three GET threads start issuing `GET /review/{albumID}` requests for random valid album IDs as fast as possible. They stop when all write groups complete.

Latency is recorded in microseconds, since the effects of interest are sub-millisecond. For each run we record per-operation mean/median/p99 latency, throughput, failure counts, and RabbitMQ queue depth (Ready and Unacked) and message rates (publish vs ack).

One property of the client matters for interpretation: with a 2-second stagger and each thread group finishing its 100 iterations in roughly 1.8 seconds, only about 10-20 write threads are active at any moment. Write throughput is therefore capped near 2,000 req/s by client pacing in every configuration; increasing from 20 to 30 groups extends duration rather than instantaneous concurrency.

## 3. Baseline Results

Baseline configuration: 16 consumers, DB connection pool 50, GET via SQL aggregate.

| Config | Write throughput | POST /albums mean | POST /review mean | GET mean | GET throughput | Queue Ready peak |
|---|---|---|---|---|---|---|
| 10x20 | 2,001 req/s | 17.755 ms | 0.631 ms | 2.867 ms | 1,045 req/s | ~25k |
| 10x30 | 1,990 req/s | 17.579 ms | 0.596 ms | 2.893 ms | 1,036 req/s | ~35k |

All writes succeeded. Publish rate is about 1.5k msg/s while ack rate is only about 1.0-1.25k msg/s, so the queue is in sustained overload: latencies are identical between 10x20 and 10x30, but the Ready peak grows from about 25k to 35k with duration. Unacked messages are pinned at about 800, which equals 16 consumers x prefetch 50, confirming that consumers are saturated.

![Baseline queue (16 consumers, DB-backed GET): Ready peaks at about 25k while Unacked is pinned at 800, i.e. consumers saturated and backlog growing](baseline.png)

## 4. Bottleneck Diagnosis and Experiment Design

Two candidate bottlenecks could explain the backlog:

1. Too few consumers: each consumer inserts reviews sequentially, so aggregate insert rate may simply be below publish rate.
2. Database contention: GET aggregate queries (about 1,000/s) compete with consumer inserts on the same MySQL instance, slowing consumption.

To separate these, we ran a 2x2 factorial experiment at 10x20: consumers (16 vs 32) crossed with GET path (SQL aggregate vs in-memory counts). The DB connection pool was held at 80 for the three later configurations.

### In-memory counts

The server maintains a map from album ID to like/dislike counts, guarded by a read-write mutex:

- At startup, counts are preloaded from MySQL with one grouped aggregate query.
- When an album is created, it is registered with counts 0/0.
- A consumer increments the in-memory count after its MySQL insert succeeds and before acking, so GET results never run ahead of the database.
- GET serves from memory on a hit. On a miss it falls back to the SQL aggregate and backfills the map.
- Consumers only increment existing entries, never create partial ones, so historical counts cannot be lost after a restart.
- An environment toggle (`REVIEW_CACHE=on/off`) selects the GET path in the same binary, keeping the comparison clean.

Trade-offs: the cache is single-instance (multiple server replicas would diverge), memory grows with the number of albums, and at-least-once redelivery can double-count, as it already could double-insert. A summary table maintained by upsert, or Redis, would be the durable multi-instance alternative.

## 5. Results

![2x2 results](a4-2x2-results.png)

| Config (10x20) | GET mean | GET p99 | GET throughput | POST /albums mean | POST /review mean | Write throughput | Queue Ready peak |
|---|---|---|---|---|---|---|---|
| 16 consumers + DB | 2.867 ms | 10.025 ms | 1,045 req/s | 17.755 ms | 0.631 ms | 2,001 req/s | ~25k |
| 32 consumers + DB | 3.813 ms | 14.913 ms | 786 req/s | 21.459 ms | 0.720 ms | 1,982 req/s | ~0 |
| 32 consumers + memory | 0.409 ms | 1.442 ms | 7,319 req/s | 18.470 ms | 0.850 ms | 1,993 req/s | ~0 |
| 16 consumers + memory | 0.401 ms | 1.308 ms | 7,456 req/s | 17.756 ms | 0.744 ms | 1,993 req/s | ~21k |

Zero failures in all configurations. The 10x30 runs show the same pattern (for example, 32 + memory: GET mean 0.403 ms at 7,420 req/s; 16 + memory: GET mean 0.392 ms at 7,638 req/s with a Ready peak of about 32k).

![Queue with 32 consumers and in-memory counts: Ready stays near zero and publish/ack rates track each other at about 1.5k msg/s](cached.png)

## 6. Interpretation

Three findings stand out.

**The GET path determines read latency.** Serving counts from memory cuts mean GET latency from 2.87-3.81 ms to about 0.40 ms and raises GET throughput from 786-1,045 req/s to about 7,300-7,500 req/s, roughly a 9x improvement, independent of consumer count. With only three closed-loop GET threads, throughput is latency-bound (3 / 0.409 ms = 7,335 req/s, matching the observed 7,319 req/s).

**Consumer count determines queue backlog.** With 16 consumers the ack rate (about 1.0-1.25k/s) stays below the publish rate (about 1.5k/s) and Ready peaks above 20k, whether or not GET queries hit the database. Our second hypothesis was therefore wrong: removing read load from MySQL did not let 16 consumers keep up. The inserts themselves are the bottleneck; each consumer sustains only about 60-75 inserts/s against Azure MySQL. Thirty-two consumers raise aggregate consumption to match publishing and keep the queue flat.

**There is an interaction effect, and the memory design removes it.** Moving to 32 consumers with DB-backed GET fixed the queue but made GET latency worse (2.867 to 3.813 ms) and album writes slower (17.755 to 21.459 ms): doubling insert concurrency increased contention on MySQL. In-memory counts remove read load from the database entirely, so 32 consumers + memory achieves the flat queue and the fast GET at the same time, and album latency recovers to 18.470 ms. The small increase in POST /review latency in memory configurations (0.72 to 0.85 ms) reflects server CPU spent handling nine times as many GET requests.

### Correctness

With in-memory counts enabled, a manual check verified end-to-end behavior: a new album returned `{"likes":"0","dislikes":"0"}`; after posting two likes and one dislike (all 201), an immediate GET returned `{"likes":"1","dislikes":"1"}` while one message was still queued, and after the queue drained it returned `{"likes":"2","dislikes":"1"}`. This directly observes the eventual-consistency window. Unknown UUIDs return 404, malformed IDs return 400, and album metadata is unaffected.

## 7. Conclusions and Future Work

The recommended configuration is 32 consumers with in-memory counts: GET mean latency 0.409 ms at 7,319 req/s, a flat queue, and unchanged write throughput with zero failures.

Lessons: measure before tuning (the read path and the queue turned out to have independent bottlenecks); a fix can move the bottleneck rather than remove it (more consumers shifted pressure onto MySQL); and a small factorial design separates effects that a one-variable-at-a-time sequence would have confounded.

Future work: replace in-memory counts with a summary table or Redis for multi-instance deployments; batch consumer inserts to raise per-consumer throughput; and remove the client's 2-second pacing to find the server's true saturation point.

### Limitations

The baseline used a DB pool of 50 while later configurations used 80, so the baseline-to-32-consumer comparison bundles two changes. Each configuration was run once at each size, database row counts grew across runs, and Azure MySQL performance can vary over time. The 10x20 and 10x30 runs of the memory configurations agree closely, which suggests the headline effects are not noise.
