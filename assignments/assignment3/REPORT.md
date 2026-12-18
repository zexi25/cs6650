# Assignment 3: Asynchronous Review Processing with RabbitMQ


**Environment:**
- **Server VM:** Azure Ubuntu 24.04.5 LTS (`Standard_F2s_v2`)
- **Database:** Azure Database for MySQL Flexible Server (`album_store`)
- **Message Broker:** RabbitMQ (local to VM, ports `5672` / `15672`)
- **Backend:** Go (Gin framework, `amqp091-go`, `go-sql-driver/mysql`)
- **Client:** Java `HttpClient` (`LoadTestClientPart2`) running from local macOS

---

## 1. System Architecture & Design

To decouple high-frequency review writes from database latency spikes, the Go-Gin backend was refactored into four modules under `package main` (`assignment3/server/`):

- **`main.go`:** Initializes the MySQL connection pool (`DB_MAX_OPEN_CONNS` / `DB_MAX_IDLE_CONNS`), the RabbitMQ `ChannelPool`, and background consumer goroutines, then registers HTTP routes on port `8080`.
- **`handlers.go`:** Implements the three API endpoints:
  - **Synchronous path (`POST /albums`, `GET /albums/:albumID`):** Directly writes to or queries the `albums` table in Azure MySQL so clients immediately receive a generated `albumID` for subsequent review calls.
  - **Asynchronous path (`POST /review/:likeornot/:albumID`):** Serializes the review payload (`albumID`, `reviewType`) into JSON, publishes it to RabbitMQ (`album_reviews_queue`), and immediately returns `201 Created` without waiting for MySQL persistence.
- **`rabbitmq.go`:** Implements a thread-safe `ChannelPool` (size `32`) using `amqp091-go` to avoid per-request channel creation overhead. To prevent `Exception (504) channel/connection is not open` errors under high concurrency, `PublishReview` checks `ch.IsClosed()` before reuse and replaces closed channels before returning them to the pool.
- **`consumer.go`:** Spawns `RMQ_CONSUMERS` (tuned between `16` and `32`) persistent worker goroutines listening on `album_reviews_queue` with `prefetchCount = 50`. Workers insert review records into the `album_reviews` table in Azure MySQL and send manual `Ack` upon success.

### Request Flow

```text
Client (Java LoadTestClientPart2)
  │
  ├── POST /albums (sync) ──────────────────────► Azure MySQL (albums)
  │
  └── POST /review/{like|dislike}/{albumID}
        │
        ▼ (ChannelPool, size=32)
      RabbitMQ (album_reviews_queue) ──► 201 Created returned immediately
        │
        ▼ (16–32 Consumer Goroutines, prefetch=50)
      Azure MySQL (album_reviews)
```

---

## 2. Load Test Setup & Methodology

The Java client (`LoadTestClientPart2`) executed **100 iterations per thread**. Each iteration performed:
1. `1 × POST /albums` (multipart upload with image + JSON profile) to retrieve `albumID`
2. `2 × POST /review/like/{albumID}`
3. `1 × POST /review/dislike/{albumID}`

All tests targeted `http://9.205.104.22:8080` from a local MacBook Air (baseline cross-network RTT ~144 ms), with a 2-thread warm-up phase and `delay = 2s` between thread groups. Three configurations were benchmarked:
1. **Baseline (`10×20`):** 16 consumers, `DB_MAX_OPEN_CONNS = 50` (80,000 requests)
2. **High Load, Untuned (`10×30`):** 16 consumers, `DB_MAX_OPEN_CONNS = 50` (120,000 requests)
3. **High Load, Tuned (`10×30`):** 32 consumers, `DB_MAX_OPEN_CONNS = 80` (120,000 requests)

---

## 3. Experimental Results

### Summary Metrics

| Configuration | Success / Fail | Wall Time (s) | Throughput (req/s) | ALL Mean / Median / P99 (ms) | POST `/albums` Mean / P99 / Max (ms) | POST `/review` Mean / P99 / Max (ms) | Peak Queue Depth |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **10×20** (16c, DB=50) | 80,000 / 0 | 100.54 | 795.67 | 158.36 / 148 / 307 | 183.18 / 1,592 / 2,168 | 150.08 / 222 / 502 | ~260 |
| **10×30** (16c, DB=50) | 120,000 / 0 | 121.01 | 991.68 | 155.39 / 149 / 180 | 175.81 / 316 / 1,996 | 148.58 / 157 / 517 | ~4.2k (`Unacked` capped at 800) |
| **10×30** (32c, DB=80) | 120,000 / 0 | 118.89 | **1,009.30** | **151.99 / 148 / 183** | **163.28 / 303 / 426** | **148.23 / 160 / 504** | **≈ 0** |

### RabbitMQ Management Console Screenshots

#### Figure 1: `10×20` Baseline (`16` consumers, `DB=50`)
![10x20 Baseline](docs/rmq_10x20_16c.png)
- Publish and delivery rates track closely up to ~1.0 k/s with a brief peak backlog of ~260 messages.

#### Figure 2: `10×30` Untuned vs. Tuned Comparison
![10x30 Comparison](docs/rmq_10x30_comparison.png)
- **Left spike (~19:58, `16` consumers, `DB=50`):** Publish rate hits ~1.4 k/s while consumption plateaus near ~1.2 k/s, causing a ~4.2k backlog with `Unacked` capped at `800` (`16 × 50`).
- **Right peak (~20:03–20:04, `32` consumers, `DB=80`):** Consumption matches publish rate at ~1.4 k/s with near-zero queued messages.

---

## 4. Analysis & Key Takeaways

1. **Effective Write-Buffering and Latency Isolation:**  
   Across both `10×30` runs, `POST /review` latency stayed nearly identical (`148.58 ms` mean / `157 ms` P99 untuned vs. `148.23 ms` mean / `160 ms` P99 tuned), sitting just above the ~144 ms network RTT floor. Even when the `16`-consumer run experienced a ~4.2k message backlog and a `1,996 ms` spike on `POST /albums`, client-facing review latency remained unaffected because RabbitMQ absorbed the write burst.
2. **Identifying and Resolving the Consumer Bottleneck:**  
   In the untuned `10×30` test (`16` consumers, `prefetch = 50`), the `Unacked` curve flatlined at exactly `800` (`16 × 50`), proving all consumers were saturated while messages accumulated in `Ready` (~3.4k). Doubling `RMQ_CONSUMERS` from `16` to `32` and expanding the MySQL connection pool from `50` to `80` aligned consumption with production (~1.4 k/s), flattened the queue backlog to ≈ 0, lifted overall throughput to **1,009.30 req/s**, and reduced `POST /albums` max latency from `1,996 ms` to `426 ms`.
3. **Reliability:**  
   All 320,000 requests across the three recorded runs completed with **0 failures**, and adding closed-channel detection/replacement in `ChannelPool` prevented channel errors from cascading during sustained load.