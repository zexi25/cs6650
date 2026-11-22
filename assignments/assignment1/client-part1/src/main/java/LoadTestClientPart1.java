import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.mime.MultipartEntityBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.util.EntityUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class LoadTestClientPart1 {
    private static final int WARMUP_THREADS = 10;
    private static final int WARMUP_ITERATIONS = 100;
    private static final int MAIN_ITERATIONS = 1000;
    private static final int MAX_RETRIES = 5;

    private static final String PROFILE_JSON =
            "{\"artist\":\"Sex Pistols\",\"title\":\"Never Mind The Bollocks!\",\"year\":\"1977\"}";
    private static byte[] imageBytes;

    private static final AtomicInteger successRequests = new AtomicInteger(0);
    private static final AtomicInteger failedRequests = new AtomicInteger(0);

    public static void main(String[] args) throws Exception {
        // 默认测试参数（也可通过命令行传入: threadGroupSize numThreadGroups delay baseUrl imagePath）
        int threadGroupSize = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        int numThreadGroups = args.length > 1 ? Integer.parseInt(args[1]) : 10;
        int delaySeconds = args.length > 2 ? Integer.parseInt(args[2]) : 2;
        String baseUrl = args.length > 3 ? args[3] : "http://9.205.104.22:8081";
        String imagePath = args.length > 4 ? args[4] : "/Users/zexi/cs6650/assignments/assignment1/nmtb.png";

        imageBytes = Files.readAllBytes(Paths.get(imagePath));

        int maxConnections = Math.max(200, threadGroupSize * numThreadGroups + 20);
        PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager();
        cm.setDefaultSocketConfig(org.apache.http.config.SocketConfig.custom()
                .setTcpNoDelay(true)
                .build());
        cm.setMaxTotal(maxConnections);
        cm.setDefaultMaxPerRoute(maxConnections);

        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(10_000)
                .setSocketTimeout(10_000)
                .setConnectionRequestTimeout(10_000)
                .build();

        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(cm)
                .setDefaultRequestConfig(requestConfig)
                .build()) {

            // 1. 预热阶段（10 线程，每线程 100 次 POST+GET，不计入正式耗时）
            System.out.println("Starting warmup phase...");
            List<Thread> warmupThreads = new ArrayList<>();
            for (int i = 0; i < WARMUP_THREADS; i++) {
                Thread t = new Thread(() -> runWorker(client, baseUrl, WARMUP_ITERATIONS, false));
                warmupThreads.add(t);
                t.start();
            }
            for (Thread t : warmupThreads) {
                t.join();
            }
            System.out.println("Warmup completed. Starting main load test...");

            // 2. 正式压测阶段（计时开始）
            long startTime = System.currentTimeMillis();
            List<Thread> allGroupThreads = new ArrayList<>();

            for (int g = 0; g < numThreadGroups; g++) {
                for (int i = 0; i < threadGroupSize; i++) {
                    Thread t = new Thread(() -> runWorker(client, baseUrl, MAIN_ITERATIONS, true));
                    allGroupThreads.add(t);
                    t.start();
                }
                // 启动完一组后等待 delaySeconds 秒再启动下一组（最后一组无需再等）
                if (g < numThreadGroups - 1 && delaySeconds > 0) {
                    Thread.sleep(delaySeconds * 1000L);
                }
            }

            // 等待所有线程组全部结束
            for (Thread t : allGroupThreads) {
                t.join();
            }

            long endTime = System.currentTimeMillis();
            double wallTimeSec = (endTime - startTime) / 1000.0;
            int totalSuccess = successRequests.get();
            double throughput = totalSuccess / wallTimeSec;

            System.out.println("==========================================");
            System.out.printf("Target Server:    %s%n", baseUrl);
            System.out.printf("Config:           groupSize=%d, numGroups=%d, delay=%ds%n",
                    threadGroupSize, numThreadGroups, delaySeconds);
            System.out.printf("Success Requests: %d%n", totalSuccess);
            System.out.printf("Failed Requests:  %d%n", failedRequests.get());
            System.out.printf("Wall Time:        %.2f s%n", wallTimeSec);
            System.out.printf("Throughput:       %.2f req/sec%n", throughput);
            System.out.println("==========================================");
        }
    }

    private static void runWorker(CloseableHttpClient client, String baseUrl, int iterations, boolean countStats) {
        String postUrl = baseUrl + "/albums";
        String getUrl = baseUrl + "/albums/1";

        for (int i = 0; i < iterations; i++) {
            boolean postOk = executeWithRetry(client, postUrl, true);
            if (countStats) {
                if (postOk) successRequests.incrementAndGet();
                else failedRequests.incrementAndGet();
            }

            boolean getOk = executeWithRetry(client, getUrl, false);
            if (countStats) {
                if (getOk) successRequests.incrementAndGet();
                else failedRequests.incrementAndGet();
            }
        }
    }

    private static boolean executeWithRetry(CloseableHttpClient client, String url, boolean isPost) {
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                if (isPost) {
                    HttpPost post = new HttpPost(url);
                    HttpEntity entity = MultipartEntityBuilder.create()
                            .addBinaryBody("image", imageBytes, ContentType.IMAGE_PNG, "nmtb.png")
                            .addTextBody("profile", PROFILE_JSON, ContentType.TEXT_PLAIN)
                            .build();
                    post.setEntity(entity);

                    try (CloseableHttpResponse response = client.execute(post)) {
                        int status = response.getStatusLine().getStatusCode();
                        EntityUtils.consume(response.getEntity());
                        if (status >= 200 && status < 300) {
                            return true;
                        }
                    }
                } else {
                    HttpGet get = new HttpGet(url);
                    try (CloseableHttpResponse response = client.execute(get)) {
                        int status = response.getStatusLine().getStatusCode();
                        EntityUtils.consume(response.getEntity());
                        if (status >= 200 && status < 300) {
                            return true;
                        }
                    }
                }
            } catch (IOException ignored) {
                // 网络瞬时抖动按失败重试处理
            }
        }
        return false;
    }
}