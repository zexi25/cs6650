# CS 6650 — Building Scalable Distributed Systems

Coursework for Northeastern University's CS 6650 (Building Scalable Distributed Systems). Across four assignments, a single Album Store service evolves from an in-memory REST API into a persistent, asynchronous, read-optimized system, with a multi-threaded Java load-testing client measuring throughput and latency at each stage.

## The system

The Album Store API supports creating albums (multipart image + JSON profile), fetching album metadata, posting like/dislike reviews, and reading review counts:

- `POST /albums`
- `GET /albums/{albumID}`
- `POST /review/{likeornot}/{albumID}`
- `GET /review/{albumID}`

Final architecture (Assignment 4): a Go (Gin) server on an Azure VM, RabbitMQ for asynchronous review writes, Azure Database for MySQL for persistence, in-memory review counts for fast reads, and a Java load-test client on a second VM in the same virtual network.

## Assignments

### Assignment 1 — REST API and load testing
Two functionally equivalent in-memory implementations (Go + Gin, and Java Servlet on Tomcat 9) plus two multi-threaded Java clients: Part 1 for baseline throughput, Part 2 for per-request latency profiling (mean/median/p99) with CSV export and throughput plots.
→ [`assignments/assignment1`](assignments/assignment1/README.md)

### Assignment 2 — Persistence with MySQL
The Go service gains a relational persistence tier (Azure MySQL Flexible Server, private VNet access, connection pooling). Load tests at 10x10 / 10x20 / 10x30 thread groups reach 1,390 req/s; analysis covers cross-region RTT dominating latency (Little's Law), connection-pool contention, and BLOB-vs-object-storage trade-offs.
→ [`assignments/assignment2/report`](assignments/assignment2/report/cs6650_assignment2_report.md)

### Assignment 3 — Asynchronous writes with RabbitMQ
Review writes are decoupled from the database: the handler publishes to RabbitMQ through a channel pool and returns 201 immediately, while consumer goroutines insert into MySQL and ack. Tuning from 16 to 32 consumers (with a larger DB pool) eliminates a ~4.2k-message backlog and reaches 1,009 req/s with zero failures across 320,000 requests.
→ [`assignments/assignment3/REPORT.md`](assignments/assignment3/REPORT.md)

### Assignment 4 — Synchronous reads under load
Adds `GET /review/{albumID}` exercised by three query threads alongside the write load, with the client moved into the same Azure VNet to remove WAN latency from the measurements. A 2x2 experiment (16 vs 32 consumers x SQL-aggregate vs in-memory counts) shows the read path and the queue have independent bottlenecks: in-memory counts cut GET latency about 9x (0.41 ms mean, 7,319 req/s), while consumer count alone controls backlog. Best configuration: 32 consumers + in-memory counts, flat queue, ~1,990 write req/s, zero failures.
→ [`assignments/assignment4/REPORT.md`](assignments/assignment4/REPORT.md)

## Repository layout

```text
assignments/
  assignment1/   # Go + Java servers, load-test clients part 1 & 2
  assignment2/   # Go server + MySQL schema, results, report
  assignment3/   # RabbitMQ async server, queue screenshots, report
  assignment4/   # GET review endpoint, in-memory counts, client, report
labs/            # lab exercises
```

## Running the final system (Assignment 4)

Prerequisites: Go, Java, RabbitMQ, and a MySQL database with the schema in `assignments/assignment4/server/schema.sql`. Configuration is via environment variables; no credentials are stored in this repo.

```bash
cd assignments/assignment4/server
go build -o album-server .

DB_USER=<user> DB_PASS=<password> DB_ADDR=<host:3306> DB_NAME=album_store \
DB_MAX_OPEN_CONNS=80 DB_MAX_IDLE_CONNS=80 \
RMQ_URL=amqp://guest:guest@localhost:5672/ RMQ_POOL_SIZE=32 RMQ_CONSUMERS=32 \
REVIEW_CACHE=on PORT=8080 ./album-server
```

`REVIEW_CACHE=on` serves review counts from memory (preloaded from MySQL at startup); `off` falls back to the SQL aggregate query, which is how the Assignment 4 A/B comparison was run from a single binary.

Load test client:

```bash
cd assignments/assignment4/client
javac -d . src/main/java/LoadTestClientPart2.java
java main.java.LoadTestClientPart2 10 20 2 http://<server-private-ip>:8080 <image.png>
```

Arguments are thread group size, number of thread groups, stagger delay in seconds, base URL, and image path. The client reports per-operation latency statistics and GET throughput, and writes per-request records to a CSV file.

## Tech stack

Go (Gin, `amqp091-go`, `go-sql-driver/mysql`) · Java (HttpClient, Servlet/Tomcat) · RabbitMQ · Azure Database for MySQL · Azure VMs / VNet · Python (matplotlib) for plots
