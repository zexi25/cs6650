# CS 6650 Assignment 2: Persistent Album Store & Load Evaluation

## 1. System Architecture & Cloud Deployment

To support durable persistence for album metadata and binary cover images under concurrent load, the Assignment 1 stateless service was extended with a relational persistence tier deployed on Microsoft Azure (`Denmark East` region):

* **Client Tier (Local Load Generator):** Multi-threaded Java `LoadTestClientPart2` (Apache `HttpClient 4.5.14` + `HttpMime`) running on macOS (Seattle, WA), executing concurrent `POST /albums` and `GET /albums/:albumID` pairs with dynamic UUID tracking.
* **Application Tier (Compute VM):** Go (`Gin` framework) REST API server compiled for `linux/amd64` and hosted on an Azure **`Standard_F2s_v2`** Ubuntu VM (2 vCPUs, 4 GiB RAM) inside virtual network `vnet-denmarkeast-1`.
* **Persistence Tier (Managed Database):** **Azure Database for MySQL Flexible Server** (`Burstable B1ms`, 1 vCore, 2 GiB RAM) deployed with **Private Access (VNet Integration)** inside a dedicated delegated subnet (`mysql-subnet`) of `vnet-denmarkeast-1` with Private DNS resolution.
* **Connection Pooling & Transport:** Configured Go's `database/sql` pool with `MaxOpenConns = 50` and `MaxIdleConns = 50`. Internal VNet traffic between the Go server and MySQL runs over private subnet routing (`require_secure_transport=OFF` within isolated VNet boundaries) to minimize TLS handshake overhead.

### Database Schema

```sql
CREATE DATABASE IF NOT EXISTS album_store;
USE album_store;

CREATE TABLE IF NOT EXISTS albums (
    album_id VARCHAR(36) PRIMARY KEY,
    artist VARCHAR(255) NOT NULL,
    title VARCHAR(255) NOT NULL,
    year VARCHAR(16) NOT NULL,
    image_size INT NOT NULL,
    image_data MEDIUMBLOB NOT NULL,
    image_url VARCHAR(512) NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

---

## 2. Load Test Results & Performance Metrics

Before each test configuration, `TRUNCATE TABLE album_store.albums;` was executed via DBeaver (over an SSH tunnel through the Azure VM) to guarantee an identical empty-table baseline and consistent storage footprint. Each test included a warmup phase (`10 × 2`, `delay = 0s`) followed by the main workload (`delay = 2s` between thread-group launches):

| Workload (`groupSize × numGroups`) | Concurrent Threads | Total Requests | Failed | Wall Time (s) | Throughput (req/s) | ALL Mean / Median / P99 (ms) | POST Mean / Median / P99 (ms) | GET Mean / Median / P99 (ms) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **`10 × 10`** | 100 | 200,000 | 0 | 350.78 | **570.16** | 165.85 / 159 / 334 | 174.71 / 165 / 350 | 156.99 / 152 / 320 |
| **`10 × 20`** | 200 | 400,000 | 0 | 387.87 | **1031.28** | 173.90 / 163 / 346 | 184.81 / 171 / 357 | 163.00 / 154 / 339 |
| **`10 × 30`** | 300 | 600,000 | 0 | 431.63 | **1390.10** | 186.26 / 169 / **515** | 203.06 / 180 / **582** | 169.46 / 157 / **450** |


<img src="../results/a2_throughput_comparison.png" alt="Throughput Over Time Comparison" width="85%" />
---

## 3. Performance Analysis & Architectural Trade-offs

### 3.1 Cross-Continental Network RTT vs. Concurrency Scaling
* Across all three runs, the minimum observed latency remained constant at **147 ms (`GET`)** and **154 ms (`POST`)**, reflecting the physical trans-Atlantic round-trip time (RTT) between the client in Seattle, WA and the Azure cluster in Denmark East.
* Under Little's Law ($L = \lambda W$), individual worker threads spend ~80–90% of each request lifecycle waiting on network transit. Consequently, doubling concurrency from **100 threads (`10 × 10`) to 200 threads (`10 × 20`)** yielded an **80.9% throughput increase** (`570.16 → 1031.28 req/s`) with negligible impact on median (`159 → 163 ms`) or P99 latency (`334 → 346 ms`).

### 3.2 Tail Latency Inflection at 300 Concurrent Threads (`10 × 30`)
* Increasing concurrency from **200 to 300 threads** pushed throughput to **1390.10 req/s (+34.8%)**, showing diminishing marginal returns alongside a distinct P99 tail-latency jump from **346 ms to 515 ms** (`POST P99` reaching **582 ms**).
* **Root Causes:**
  1. **Connection Pool Contention:** Up to 300 concurrent HTTP handlers multiplexed onto `MaxOpenConns = 50` database connections, introducing brief queue wait times during burst arrivals.
  2. **Database Write & I/O Saturation:** On the 1-vCore `Burstable B1ms` tier, 300,000 concurrent `INSERT` statements carrying binary `MEDIUMBLOB` payloads intensified InnoDB redo-log flushing (`fsync`) and disk IOPS contention.

### 3.3 Read/Write Asymmetry & Storage Design Trade-offs
* **`GET` vs. `POST` Latency:** `GET /albums/:albumID` performs a primary-key lookup (`VARCHAR(36)`) selecting only metadata columns (`artist`, `title`, `year`) without transferring `image_data`, keeping server-side execution around ~10–22 ms across all loads. Conversely, `POST /albums` incurs multipart form parsing, binary payload transfer over the VNet, and transactional disk writes (~27–49 ms server-side).
* **`MEDIUMBLOB` vs. Object Storage (`Azure Blob Storage`):** Storing binary images directly in MySQL `MEDIUMBLOB` simplifies transactional atomicity (no orphaned files if an `INSERT` fails) and avoids extra external HTTP hops for small payloads. However, at production scale with larger media files, decoupling binary storage to **Azure Blob Storage** and persisting only the resulting `image_url` in MySQL would substantially reduce database storage growth, backup overhead, and InnoDB buffer-pool pressure.