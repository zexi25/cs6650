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

public class LoadTestClientPart2 {

    private static final int ITERATIONS_PER_THREAD = 100;
    private static final Pattern ALBUM_ID_PATTERN = Pattern.compile("\"albumID\"\\s*:\\s*\"([^\"]+)\"");

    private static final AtomicInteger successfulRequests = new AtomicInteger(0);
    private static final AtomicInteger failedRequests = new AtomicInteger(0);
    private static final ConcurrentLinkedQueue<Record> records = new ConcurrentLinkedQueue<>();

    static class Record {
        final long startTime;
        final String requestType;
        final long latencyMs;
        final int responseCode;

        Record(long startTime, String requestType, long latencyMs, int responseCode) {
            this.startTime = startTime;
            this.requestType = requestType;
            this.latencyMs = latencyMs;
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

        System.out.printf("Starting A3 Load Test -> %s | threadGroupSize=%d, numThreadGroups=%d, delay=%ds, iterations=%d%n",
                baseUrl, threadGroupSize, numThreadGroups, delaySeconds, ITERATIONS_PER_THREAD);

        // 1. 预热阶段 (可选 2 个线程跑 10 次，确保连接池和 TCP 预热完毕)
        warmUp(client, baseUrl, boundary, multipartBody);

        // 2. 正式压测阶段
        int totalThreads = threadGroupSize * numThreadGroups;
        ExecutorService executor = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch allDone = new CountDownLatch(totalThreads);

        long wallStart = System.currentTimeMillis();

        for (int g = 0; g < numThreadGroups; g++) {
            for (int t = 0; t < threadGroupSize; t++) {
                executor.submit(() -> {
                    try {
                        for (int i = 0; i < ITERATIONS_PER_THREAD; i++) {
                            // (1) POST /albums 并解析 albumID
                            String albumID = postAlbum(client, baseUrl, boundary, multipartBody);
                            if (albumID == null) {
                                continue;
                            }
                            // (2) POST 2 likes and 1 dislike
                            postReview(client, baseUrl, "like", albumID);
                            postReview(client, baseUrl, "like", albumID);
                            postReview(client, baseUrl, "dislike", albumID);
                        }
                    } finally {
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
        executor.shutdown();

        double wallTimeSec = (wallEnd - wallStart) / 1000.0;
        int ok = successfulRequests.get();
        int fail = failedRequests.get();
        double throughput = ok / wallTimeSec;

        System.out.println("\n================ A3 LOAD TEST RESULTS ================");
        System.out.printf("Successful requests : %d%n", ok);
        System.out.printf("Failed requests     : %d%n", fail);
        System.out.printf("Total Wall Time     : %.2f seconds%n", wallTimeSec);
        System.out.printf("Overall Throughput  : %.2f req/sec%n", throughput);

        printStats("ALL REQUESTS", records);
        printStats("POST /albums", filterByType("POST_ALBUM"));
        printStats("POST /review", filterByType("POST_REVIEW"));

        String csvName = String.format("a3_results_%dx%d.csv", threadGroupSize, numThreadGroups);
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
        long start = System.currentTimeMillis();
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
            long latency = System.currentTimeMillis() - start;
            records.add(new Record(start, "POST_ALBUM", latency, status));
        }
        return albumID;
    }

    private static void postReview(HttpClient client, String baseUrl, String likeOrNot, String albumID) {
        long start = System.currentTimeMillis();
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
            long latency = System.currentTimeMillis() - start;
            records.add(new Record(start, "POST_REVIEW", latency, status));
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
            latencies.add(r.latencyMs);
        }
        if (latencies.isEmpty()) {
            return;
        }
        Collections.sort(latencies);
        int n = latencies.size();
        double sum = 0;
        for (long l : latencies) sum += l;
        double mean = sum / n;
        long median = latencies.get(n / 2);
        long p99 = latencies.get((int) Math.min(n - 1, Math.floor(n * 0.99)));
        long min = latencies.get(0);
        long max = latencies.get(n - 1);

        System.out.printf("%n--- %s (count=%d) ---%n", label, n);
        System.out.printf("Mean: %.2f ms | Median: %d ms | P99: %d ms | Min: %d ms | Max: %d ms%n",
                mean, median, p99, min, max);
    }

    private static void writeCsv(String fileName) {
        try (PrintWriter pw = new PrintWriter(new FileWriter(fileName))) {
            pw.println("start_time,request_type,latency_ms,response_code");
            for (Record r : records) {
                pw.printf("%d,%s,%d,%d%n", r.startTime, r.requestType, r.latencyMs, r.responseCode);
            }
        } catch (Exception e) {
            System.err.println("Failed to write CSV: " + e.getMessage());
        }
    }
}