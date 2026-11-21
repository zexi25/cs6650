# CS6650 Lab 3: Simple Performance Analysis & Little's Law

## 1. Architecture & Setup
- **Server:** `HelloWorldServlet` (`/cs6650-lab2/hello`) deployed on Azure VM (Ubuntu, Tomcat 9, Java 17) with a simulated `1000ms` processing delay (`Thread.sleep(1000)`).
- **Client:** Standalone Maven project (`lab3-http-client`) using Apache `HttpClient 4.5.14` with `PoolingHttpClientConnectionManager` (`maxTotal=200`, `defaultMaxPerRoute=200`) spawning `100` concurrent threads.

## 2. Experimental Results (100 Concurrent Client Requests)

| Configuration | Client Threads | Tomcat `maxThreads` | Effective Concurrency ($N$) | Total Wall Time | Measured Throughput ($\lambda$) |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **Default Pool** | 100 | 200 | 100 | **1,435 ms** | **69.69 req/sec** |
| **Constrained Pool** | 100 | 10 | 10 | **10,431 ms** | **9.59 req/sec** |

## 3. Little's Law Analysis ($N = \lambda \times W$)
- **Default (`maxThreads = 200`):** All 100 client requests are accepted immediately by Tomcat ($N = \min(100, 200) = 100$). With $W \approx 1.435\text{ s}$ ($1.0\text{ s}$ sleep + network RTT/handshake), theoretical throughput $\lambda = 100 / 1.435 = 69.69\text{ req/sec}$.
- **Constrained (`maxThreads = 10`):** Server thread pool becomes the bottleneck ($N = \min(100, 10) = 10$). Requests are processed in 10 sequential waves of 10 concurrent requests each ($10 \times 1\text{ s} \approx 10\text{ s}$ plus network overhead), dropping throughput to $\lambda = 10 / 1.043 \approx 9.59\text{ req/sec}$.
- **Assignment 1 Throughput Estimate:** Assuming service processing time $W = 1\text{–}5\text{ ms}$ ($0.001\text{–}0.005\text{ s}$) plus ~`15–20 ms` network RTT ($W_{\text{total}} \approx 0.02\text{ s}$) with `200` Tomcat threads, expected system throughput is $\lambda = 200 / 0.02 \approx 10,000\text{ req/sec}$ (theoretical server-side ceiling up to $40,000\text{ req/sec}$ without network latency).