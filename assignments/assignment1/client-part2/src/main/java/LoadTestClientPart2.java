import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.config.SocketConfig;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.mime.MultipartEntityBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.util.EntityUtils;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LoadTestClientPart2 {
    private static final int WARMUP_THREADS = 10;
    private static final int WARMUP_ITERATIONS = 100;
    private static final int MAIN_ITERATIONS = 1000;
    private static final int MAX_RETRIES = 5;

    private static final String PROFILE_JSON =
            "{\"artist\":\"Sex Pistols\",\"title\":\"Never Mind The Bollocks!\",\"year\":\"1977\"}";
    private static final Pattern ALBUM_ID_PATTERN = Pattern.compile("\"albumID\"\\s*:\\s*\"([^\"]+)\"");
    private static byte[] imageBytes;

    private static final AtomicInteger successRequests = new AtomicInteger(0);
    private static final AtomicInteger failedRequests = new AtomicInteger(0);

    static class RequestRecord {
        final long startTimeMs;
        final String requestType;
        final long latencyMs;
        final int responseCode;

        RequestRecord(long startTimeMs, String requestType, long latencyMs, int responseCode) {
            this.startTimeMs = startTimeMs;
            this.requestType = requestType;
            this.latencyMs = latencyMs;
            this.responseCode = responseCode;
        }
    }

    public static void main(String[] args) throws Exception {
        int threadGroupSize = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        int numThreadGroups = args.length > 1 ? Integer.parseInt(args[1]) : 30;
        int delaySeconds = args.length > 2 ? Integer.parseInt(args[2]) : 2;
        String baseUrl = args.length > 3 ? args[3] : "http://localhost:8080";
        String outputPrefix = args.length > 4 ? args[4] : "results_a2";
        String imagePath = args.length > 5 ? args[5] : "/Users/zexi/cs6650/assignments/assignment1/nmtb.png";

        imageBytes = Files.readAllBytes(Paths.get(imagePath));

        int maxConnections = Math.max(200, threadGroupSize * numThreadGroups + 20);
        PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager();
        cm.setMaxTotal(maxConnections);
        cm.setDefaultMaxPerRoute(maxConnections);
        cm.setDefaultSocketConfig(SocketConfig.custom().setTcpNoDelay(true).build());

        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(10_000)
                .setSocketTimeout(10_000)
                .setConnectionRequestTimeout(10_000)
                .build();

        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(cm)
                .setDefaultRequestConfig(requestConfig)
                .build()) {

            // 1. 预热阶段
            System.out.println("Starting warmup phase...");
            List<Thread> warmupThreads = new ArrayList<>();
            for (int i = 0; i < WARMUP_THREADS; i++) {
                Thread t = new Thread(() -> runWorker(client, baseUrl, WARMUP_ITERATIONS, null));
                warmupThreads.add(t);
                t.start();
            }
            for (Thread t : warmupThreads) {
                t.join();
            }
            System.out.println("Warmup completed. Starting main load test...");

            // 2. 正式压测阶段
            int totalThreads = threadGroupSize * numThreadGroups;
            List<List<RequestRecord>> perThreadRecords = Collections.synchronizedList(new ArrayList<>(totalThreads));
            List<Thread> allGroupThreads = new ArrayList<>(totalThreads);

            long testStartTime = System.currentTimeMillis();

            for (int g = 0; g < numThreadGroups; g++) {
                for (int i = 0; i < threadGroupSize; i++) {
                    List<RequestRecord> localRecords = new ArrayList<>(MAIN_ITERATIONS * 2);
                    perThreadRecords.add(localRecords);
                    Thread t = new Thread(() -> runWorker(client, baseUrl, MAIN_ITERATIONS, localRecords));
                    allGroupThreads.add(t);
                    t.start();
                }
                if (g < numThreadGroups - 1 && delaySeconds > 0) {
                    Thread.sleep(delaySeconds * 1000L);
                }
            }

            for (Thread t : allGroupThreads) {
                t.join();
            }

            long testEndTime = System.currentTimeMillis();
            double wallTimeSec = (testEndTime - testStartTime) / 1000.0;
            int totalSuccess = successRequests.get();
            double throughput = totalSuccess / wallTimeSec;

            // 3. 汇总统计与导出 CSV
            List<Long> postLatencies = new ArrayList<>();
            List<Long> getLatencies = new ArrayList<>();
            List<Long> allLatencies = new ArrayList<>();
            TreeMap<Integer, Integer> throughputPerSecond = new TreeMap<>();

            String rawCsvPath = outputPrefix + "_raw.csv";
            try (BufferedWriter writer = new BufferedWriter(new FileWriter(rawCsvPath))) {
                writer.write("startTimeMs,requestType,latencyMs,responseCode\n");
                for (List<RequestRecord> threadList : perThreadRecords) {
                    for (RequestRecord rec : threadList) {
                        writer.write(rec.startTimeMs + "," + rec.requestType + "," + rec.latencyMs + "," + rec.responseCode + "\n");
                        allLatencies.add(rec.latencyMs);
                        if ("POST".equals(rec.requestType)) {
                            postLatencies.add(rec.latencyMs);
                        } else {
                            getLatencies.add(rec.latencyMs);
                        }
                        int secondBucket = (int) ((rec.startTimeMs - testStartTime) / 1000L);
                        throughputPerSecond.merge(secondBucket, 1, Integer::sum);
                    }
                }
            }

            String plotCsvPath = outputPrefix + "_throughput_per_sec.csv";
            try (BufferedWriter writer = new BufferedWriter(new FileWriter(plotCsvPath))) {
                writer.write("second,requests_per_sec\n");
                for (var entry : throughputPerSecond.entrySet()) {
                    writer.write(entry.getKey() + "," + entry.getValue() + "\n");
                }
            }

            System.out.println("==========================================");
            System.out.printf("Target Server:    %s%n", baseUrl);
            System.out.printf("Config:           groupSize=%d, numGroups=%d, delay=%ds%n",
                    threadGroupSize, numThreadGroups, delaySeconds);
            System.out.printf("Success Requests: %d | Failed: %d%n", totalSuccess, failedRequests.get());
            System.out.printf("Wall Time:        %.2f s%n", wallTimeSec);
            System.out.printf("Throughput:       %.2f req/sec%n", throughput);
            System.out.println("------------------------------------------");
            printLatencyStats("ALL ", allLatencies);
            printLatencyStats("POST", postLatencies);
            printLatencyStats("GET ", getLatencies);
            System.out.println("------------------------------------------");
            System.out.println("Saved raw log CSV:  " + rawCsvPath);
            System.out.println("Saved plot data CSV:" + plotCsvPath);
            System.out.println("==========================================");
        }
    }

    private static void printLatencyStats(String label, List<Long> latencies) {
        if (latencies.isEmpty()) return;
        Collections.sort(latencies);
        int n = latencies.size();
        long sum = 0;
        for (long v : latencies) sum += v;
        double mean = (double) sum / n;
        long median = latencies.get(n / 2);
        long p99 = latencies.get((int) Math.min(n - 1, Math.ceil(n * 0.99) - 1));
        long min = latencies.get(0);
        long max = latencies.get(n - 1);

        System.out.printf("[%s] Mean: %.2f ms | Median: %d ms | P99: %d ms | Min: %d ms | Max: %d ms%n",
                label, mean, median, p99, min, max);
    }

    private static void runWorker(CloseableHttpClient client, String baseUrl, int iterations, List<RequestRecord> records) {
        String postUrl = baseUrl + "/albums";

        for (int i = 0; i < iterations; i++) {
            // 1. 先 POST 创建记录并解析返回的真实 albumID
            String albumID = executePostWithRetry(client, postUrl, records);
            // 2. 用拿到的 albumID 发起 GET 查询；若 POST 失败则记录 GET 失败
            if (albumID != null) {
                executeGetWithRetry(client, baseUrl + "/albums/" + albumID, records);
            } else if (records != null) {
                failedRequests.incrementAndGet();
            }
        }
    }

    private static String executePostWithRetry(CloseableHttpClient client, String url, List<RequestRecord> records) {
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            long reqStart = System.currentTimeMillis();
            try {
                HttpPost post = new HttpPost(url);
                HttpEntity entity = MultipartEntityBuilder.create()
                        .addBinaryBody("image", imageBytes, ContentType.IMAGE_PNG, "nmtb.png")
                        .addTextBody("profile", PROFILE_JSON, ContentType.TEXT_PLAIN)
                        .build();
                post.setEntity(entity);

                try (CloseableHttpResponse response = client.execute(post)) {
                    int status = response.getStatusLine().getStatusCode();
                    String body = response.getEntity() != null
                            ? EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8)
                            : "";
                    long latency = System.currentTimeMillis() - reqStart;

                    if (status >= 200 && status < 300) {
                        String albumID = extractAlbumID(body);
                        if (albumID != null) {
                            if (records != null) {
                                records.add(new RequestRecord(reqStart, "POST", latency, status));
                                successRequests.incrementAndGet();
                            }
                            return albumID;
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }
        if (records != null) {
            failedRequests.incrementAndGet();
        }
        return null;
    }

    private static void executeGetWithRetry(CloseableHttpClient client, String url, List<RequestRecord> records) {
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            long reqStart = System.currentTimeMillis();
            try {
                HttpGet get = new HttpGet(url);
                try (CloseableHttpResponse response = client.execute(get)) {
                    int status = response.getStatusLine().getStatusCode();
                    EntityUtils.consume(response.getEntity());
                    long latency = System.currentTimeMillis() - reqStart;

                    if (status >= 200 && status < 300) {
                        if (records != null) {
                            records.add(new RequestRecord(reqStart, "GET", latency, status));
                            successRequests.incrementAndGet();
                        }
                        return;
                    }
                }
            } catch (IOException ignored) {
            }
        }
        if (records != null) {
            failedRequests.incrementAndGet();
        }
    }

    private static String extractAlbumID(String json) {
        Matcher matcher = ALBUM_ID_PATTERN.matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }
}