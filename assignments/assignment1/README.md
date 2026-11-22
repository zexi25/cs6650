# CS6650 Assignment 1: RESTful Album Store & Multi-Threaded Load Testing

This repository contains two functionally equivalent in-memory RESTful backend implementations (**Go + Gin** and **Java Servlet + Apache Tomcat 9**) alongside two multi-threaded Java load-testing clients (**Part 1** for baseline throughput benchmarking and **Part 2** for lock-free per-request latency profiling and CSV telemetry export).

## Repository Structure

```text
assignment1/
├── go-server/           # Go (Gin) REST API server implementation
├── java-server/         # Java Servlet (Tomcat 9) REST API server implementation
├── client-part1/        # Multi-threaded throughput load test client
├── client-part2/        # Lock-free latency & percentile profiling load test client
└── plot_throughput.py   # Matplotlib visualization script for throughput over time
```

---

## 1. Server Deployment & Startup

Both servers expose identical endpoints:
- `POST /albums` (`multipart/form-data` with binary `image` and JSON `profile`)
- `GET /albums/{id}` (returns JSON album metadata)

### Go Server (Port `8081`)
```bash
cd go-server
go mod download
go build -o server main.go
./server
```

### Java Servlet Server (Tomcat 9, Port `8080`)
```bash
cd java-server
mvn clean package
# Deploy target/albumstore-java.war to Tomcat's webapps/ directory:
sudo cp target/albumstore-java.war /opt/tomcat/webapps/
sudo systemctl restart tomcat
```

---

## 2. Load Test Clients

### Client Part 1: Baseline Throughput Benchmark
Executes a warmup phase (`10` threads × `100` iterations) followed by staggered thread groups (`1,000` `POST + GET` iterations per thread).

**Build:**
```bash
cd client-part1
mvn clean compile
```

**Run:**
```bash
mvn exec:java -Dexec.mainClass="LoadTestClientPart1" \
  -Dexec.args="<threadGroupSize> <numThreadGroups> <delaySeconds> <baseUrl> [imagePath]"
```

**Parameters:**
- `threadGroupSize` (default: `10`): Number of concurrent threads per group.
- `numThreadGroups` (default: `10`): Total number of thread groups launched.
- `delaySeconds` (default: `2`): Delay in seconds between launching consecutive groups.
- `baseUrl` (default: `http://9.205.104.22:8081`): Target server base URL (use `http://<IP>:8080/albumstore-java` for Java Tomcat).
- `imagePath` (optional): Path to the test PNG payload.

**Example Commands:**
```bash
# Go Server (300 concurrent threads, 600,000 requests)
java -cp target/classes:... LoadTestClientPart1 10 30 2 [http://9.205.104.22:8081](http://9.205.104.22:8081)

# Java Server (300 concurrent threads, 600,000 requests)
java -cp target/classes:... LoadTestClientPart1 10 30 2 [http://9.205.104.22:8080/albumstore-java](http://9.205.104.22:8080/albumstore-java)
```

---

### Client Part 2: Latency Profiling & CSV Export
Uses thread-local `ArrayList` buffers to record per-request start timestamps, HTTP methods, latencies, and status codes without lock contention, computing `Mean`, `Median`, `P99`, `Min`, and `Max` metrics after test completion.

**Build:**
```bash
cd client-part2
mvn clean compile
```

**Run:**
```bash
java -cp target/classes:... LoadTestClientPart2 \
  <threadGroupSize> <numThreadGroups> <delaySeconds> <baseUrl> [outputPrefix] [imagePath]
```

**Parameters:**
- `threadGroupSize` (default: `10`): Threads per group.
- `numThreadGroups` (default: `30`): Total thread groups.
- `delaySeconds` (default: `2`): Stagger delay between groups in seconds.
- `baseUrl` (default: `http://9.205.104.22:8081`): Target server endpoint URL.
- `outputPrefix` (default: `results`): Prefix for generated `<prefix>_raw.csv` and `<prefix>_throughput_per_sec.csv` files.
- `imagePath` (optional): Path to test image file.

---

## 3. Generating Throughput Plots

After running Client Part 2 for both backends (`go_10x30` and `java_10x30`), generate the comparative throughput-over-time chart:

```bash
pip3 install pandas matplotlib
python3 plot_throughput.py
```