package main.java;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;


public class LoadTestClientPart2 {

    private static final int ITERATIONS_PER_THREAD = 100;
    private static final Pattern ALBUM_ID_PATTERN = Pattern.compile("\"albumID\"\\s*:\\s*\"([^\"]+)\"");

    private static final AtomicInteger successfulRequests = new AtomicInteger(0);
    private static final AtomicInteger failedRequests = new AtomicInteger(0);
    private static final ConcurrentLinkedQueue<Record> records = new ConcurrentLinkedQueue<>();
    // Assignment 4: GET 查询线程相关状态
    private static final ConcurrentLinkedQueue<String> firstGroupAlbumIDs = new ConcurrentLinkedQueue<>();
    private static final AtomicBoolean queryRunning = new AtomicBoolean(false);
    private static final AtomicBoolean loadTestFinished = new AtomicBoolean(false);
    private static final AtomicInteger querySuccessfulRequests = new AtomicInteger(0);
    private static final AtomicInteger queryFailedRequests = new AtomicInteger(0);
    private static final List<Thread> queryThreads = Collections.synchronizedList(new ArrayList<>());
    private static final Object queryLock = new Object();
    private static volatile long queryStartMs = 0;
    private static volatile long queryStopMs = 0;


    static class Record {
        final long startTime;
        final String requestType;
        final long latencyMicros;
        final int responseCode;

        Record(long startTime, String requestType, long latencyMs, int responseCode) {
            this.startTime = startTime;
            this.requestType = requestType;
            this.latencyMicros = latencyMs;
            this.responseCode = responseCode;
        }
    }

    public static void main(String[] args) throws Exception {
        // 支持命令行传参: <threadGroupSize> <numThreadGroups> <delaySeconds> <serverUrl> [imagePath]
        int threadGroupSize = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        int numThreadGroups = args.length > 1 ? Integer.parseInt(args[1]) : 20;
        int delaySeconds    = args.length > 2 ? Integer.parseInt(args[2]) : 2;
        String baseUrl      = args.length > 3 ? args[3] : "http://9.205.104.22:8080";
        String imagePath    = args.length > 4 ? args[4] : "nmtb.png";

        byte[] imageBytes;
        File imgFile = new File(imagePath);
        if (imgFile.exists()) {
            imageBytes = Files.readAllBytes(imgFile.toPath());
        } else {
            // 若当前目录没有测试图片，自动生成一段占位字节用于压测
            imageBytes = new byte[1024];
            Arrays.fill(imageBytes, (byte) 1);
            System.out.println("[WARN] Image not found at " + imagePath + ", using 1KB dummy bytes.");
        }

        String boundary = "----CS6650Boundary" + System.currentTimeMillis();
        byte[] multipartBody = buildMultipartBody(boundary, imageBytes);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        System.out.printf("Starting A4 Load Test -> %s | threadGroupSize=%d, numThreadGroups=%d, delay=%ds, iterations=%d%n",
                baseUrl, threadGroupSize, numThreadGroups, delaySeconds, ITERATIONS_PER_THREAD);

        // 1. 预热阶段 (可选 2 个线程跑 10 次，确保连接池和 TCP 预热完毕)
        warmUp(client, baseUrl, boundary, multipartBody);

        // 2. 正式压测阶段
        int totalThreads = threadGroupSize * numThreadGroups;
        ExecutorService executor = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch allDone = new CountDownLatch(totalThreads);
        CountDownLatch firstGroupDone = new CountDownLatch(threadGroupSize);

        long wallStart = System.currentTimeMillis();

// Coordinator: 等第一组线程全部完成, 然后启动 3 个 GET 查询线程
        Thread coordinator = new Thread(() -> {
            try {
                firstGroupDone.await();
            } catch (InterruptedException e) {
                return;
            }
            List<String> validAlbumIDs = new ArrayList<>(firstGroupAlbumIDs);
            if (validAlbumIDs.isEmpty()) {
                System.out.println("[WARN] No valid albumIDs from first group, GET threads not started.");
                return;
            }
            synchronized (queryLock) {
                if (loadTestFinished.get()) {
                    return;
                }
                queryRunning.set(true);
                queryStartMs = System.currentTimeMillis();
                for (int i = 0; i < 3; i++) {
                    Thread t = new Thread(() -> {
                        while (queryRunning.get()) {
                            String albumID = validAlbumIDs.get(
                                    ThreadLocalRandom.current().nextInt(validAlbumIDs.size()));
                            getReview(client, baseUrl, albumID);
                        }
                    });
                    t.setDaemon(true);
                    queryThreads.add(t);
                    t.start();
                }
            }
            System.out.printf("First thread group done (%d valid albumIDs), started 3 GET query threads.%n",
                    validAlbumIDs.size());
        });
        coordinator.setDaemon(true);
        coordinator.start();

        for (int g = 0; g < numThreadGroups; g++) {
            final int groupIndex = g;
            for (int t = 0; t < threadGroupSize; t++) {
                executor.submit(() -> {
                    try {
                        for (int i = 0; i < ITERATIONS_PER_THREAD; i++) {
                            String albumID = postAlbum(client, baseUrl, boundary, multipartBody);
                            if (albumID == null) {
                                continue;
                            }
                            // 只收集第一组的 albumID, 保证 GET 查的一定是已存在的 album
                            if (groupIndex == 0) {
                                firstGroupAlbumIDs.add(albumID);
                            }
                            postReview(client, baseUrl, "like", albumID);
                            postReview(client, baseUrl, "like", albumID);
                            postReview(client, baseUrl, "dislike", albumID);
                        }
                    } finally {
                        if (groupIndex == 0) {
                            firstGroupDone.countDown();
                        }
                        allDone.countDown();
                    }
                });
            }
            if (g < numThreadGroups - 1 && delaySeconds > 0) {
                Thread.sleep(delaySeconds * 1000L);
            }
        }

        allDone.await();
        long wallEnd = System.currentTimeMillis();

// 所有写入线程完成 -> 停止 GET 查询线程并等待它们退出
        List<Thread> threadsToJoin;
        synchronized (queryLock) {
            loadTestFinished.set(true);
            queryRunning.set(false);
            queryStopMs = wallEnd;
            threadsToJoin = new ArrayList<>(queryThreads);
        }
        for (Thread t : threadsToJoin) {
            t.join();
        }
        executor.shutdown();


        double wallTimeSec = (wallEnd - wallStart) / 1000.0;
        int ok = successfulRequests.get();
        int fail = failedRequests.get();
        double throughput = ok / wallTimeSec;

        System.out.println("\n================ A4 LOAD TEST RESULTS ================");
        System.out.printf("Successful requests : %d%n", ok);
        System.out.printf("Failed requests     : %d%n", fail);
        System.out.printf("Total Wall Time     : %.2f seconds%n", wallTimeSec);
        System.out.printf("Overall Throughput  : %.2f req/sec%n", throughput);

        printStats("ALL REQUESTS", records);
        printStats("POST /albums", filterByType("POST_ALBUM"));
        printStats("POST /review", filterByType("POST_REVIEW"));
        printStats("GET /review", filterByType("GET_REVIEW"));
        double queryDurationSec = Math.max(1, queryStopMs - queryStartMs) / 1000.0;
        System.out.printf("GET query threads : 3 threads, %.2f seconds%n", queryDurationSec);
        System.out.printf("GET successful : %d%n", querySuccessfulRequests.get());
        System.out.printf("GET failed : %d%n", queryFailedRequests.get());
        System.out.printf("GET Throughput : %.2f req/sec%n",
                querySuccessfulRequests.get() / queryDurationSec);

        String csvName = String.format("a4_results_%dx%d.csv", threadGroupSize, numThreadGroups);
        writeCsv(csvName);
        System.out.println("Saved detailed metrics to: " + csvName);
    }

    private static void warmUp(HttpClient client, String baseUrl, String boundary, byte[] multipartBody) {
        System.out.println("Running warm-up (2 threads x 10 iterations)...");
        try {
            for (int i = 0; i < 10; i++) {
                String albumID = postAlbum(client, baseUrl, boundary, multipartBody);
                if (albumID != null) {
                    postReview(client, baseUrl, "like", albumID);
                }
            }
        } catch (Exception ignored) {
        }
        // 清空预热统计
        records.clear();
        successfulRequests.set(0);
        failedRequests.set(0);
        System.out.println("Warm-up complete.\n");
    }

    private static String postAlbum(HttpClient client, String baseUrl, String boundary, byte[] body) {
        long startWall = System.currentTimeMillis();
        long startNano = System.nanoTime();
        int status = -1;
        String albumID = null;

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/albums"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();

            HttpResponse<String> response = executeWithRetry(client, request, 3);
            status = response.statusCode();
            if (status == 200 || status == 201) {
                successfulRequests.incrementAndGet();
                Matcher m = ALBUM_ID_PATTERN.matcher(response.body());
                if (m.find()) {
                    albumID = m.group(1);
                }
            } else {
                failedRequests.incrementAndGet();
            }
        } catch (Exception e) {
            failedRequests.incrementAndGet();
        } finally {
            long latencyMicros = (System.nanoTime() - startNano) / 1_000;
            records.add(new Record(startWall, "POST_ALBUM", latencyMicros, status));
        }
        return albumID;
    }

    private static void postReview(HttpClient client, String baseUrl, String likeOrNot, String albumID) {
        long startWall = System.currentTimeMillis();
        long startNano = System.nanoTime();
        int status = -1;

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/review/" + likeOrNot + "/" + albumID))
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();

            HttpResponse<String> response = executeWithRetry(client, request, 3);
            status = response.statusCode();
            if (status == 200 || status == 201) {
                successfulRequests.incrementAndGet();
            } else {
                failedRequests.incrementAndGet();
            }
        } catch (Exception e) {
            failedRequests.incrementAndGet();
        } finally {
            long latencyMicros = (System.nanoTime() - startNano) / 1_000;
            records.add(new Record(startWall, "POST_REVIEW", latencyMicros, status));
        }
    }

    private static void getReview(HttpClient client, String baseUrl, String albumID) {
        long startNano = System.nanoTime();
        int status = -1;
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/review/" + albumID))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            // GET 不做 retry, 保证 latency 统计干净
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            status = response.statusCode();
            if (status == 200) {
                querySuccessfulRequests.incrementAndGet();
            } else {
                queryFailedRequests.incrementAndGet();
            }
        } catch (Exception e) {
            queryFailedRequests.incrementAndGet();
        } finally {
            long latencyMicros = (System.nanoTime() - startNano) / 1_000;
            records.add(new Record(System.currentTimeMillis(), "GET_REVIEW", latencyMicros, status));
        }
    }


    private static HttpResponse<String> executeWithRetry(HttpClient client, HttpRequest request, int maxRetries) throws Exception {
        Exception lastEx = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                HttpResponse<String> res = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() < 500 || attempt == maxRetries) {
                    return res;
                }
            } catch (Exception e) {
                lastEx = e;
                if (attempt == maxRetries) {
                    throw e;
                }
            }
            Thread.sleep(50L * (attempt + 1));
        }
        throw lastEx != null ? lastEx : new RuntimeException("Request failed after retries");
    }

    private static byte[] buildMultipartBody(String boundary, byte[] imageBytes) {
        StringBuilder sb = new StringBuilder();
        sb.append("--").append(boundary).append("\r\n");
        sb.append("Content-Disposition: form-data; name=\"profile\"\r\n");
        sb.append("Content-Type: application/json\r\n\r\n");
        sb.append("{\"artist\":\"Sex Pistols\",\"title\":\"Never Mind The Bollocks!\",\"year\":\"1977\"}\r\n");

        sb.append("--").append(boundary).append("\r\n");
        sb.append("Content-Disposition: form-data; name=\"image\"; filename=\"nmtb.png\"\r\n");
        sb.append("Content-Type: image/png\r\n\r\n");

        byte[] header = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] footer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);

        byte[] full = new byte[header.length + imageBytes.length + footer.length];
        System.arraycopy(header, 0, full, 0, header.length);
        System.arraycopy(imageBytes, 0, full, header.length, imageBytes.length);
        System.arraycopy(footer, 0, full, header.length + imageBytes.length, footer.length);
        return full;
    }

    private static List<Record> filterByType(String type) {
        List<Record> filtered = new ArrayList<>();
        for (Record r : records) {
            if (type.equals(r.requestType)) {
                filtered.add(r);
            }
        }
        return filtered;
    }

    private static void printStats(String label, Iterable<Record> list) {
        List<Long> latencies = new ArrayList<>();
        for (Record r : list) {
            latencies.add(r.latencyMicros);
        }
        if (latencies.isEmpty()) {
            return;
        }
        Collections.sort(latencies);
        int n = latencies.size();
        long sum = 0;
        for (long l : latencies) sum += l;
        double meanMs = sum / (double) n / 1000.0;
        double medianMs = latencies.get(n / 2) / 1000.0;
        double p99Ms = latencies.get((int) Math.min(n - 1, Math.floor(n * 0.99))) / 1000.0;
        double minMs = latencies.get(0) / 1000.0;
        double maxMs = latencies.get(n - 1) / 1000.0;

        System.out.printf("%n--- %s (count=%d) ---%n", label, n);
        System.out.printf("Mean: %.3f ms | Median: %.3f ms | P99: %.3f ms | Min: %.3f ms | Max: %.3f ms%n",
                meanMs, medianMs, p99Ms, minMs, maxMs);

    }



    private static void writeCsv(String fileName) {
        try (PrintWriter pw = new PrintWriter(new FileWriter(fileName))) {
            pw.println("start_time,request_type,latency_us,response_code");
            for (Record r : records) {
                pw.printf("%d,%s,%d,%d%n", r.startTime, r.requestType, r.latencyMicros, r.responseCode);
            }
        } catch (Exception e) {
            System.err.println("Failed to write CSV: " + e.getMessage());
        }
    }
}