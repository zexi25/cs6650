import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.util.EntityUtils;

import java.util.concurrent.CountDownLatch;

public class MultithreadedClient {
    private static final String URL = "http://9.205.104.22:8080/cs6650-lab2/hello";
    private static final int NUM_THREADS = 100;

    public static void main(String[] args) throws Exception {
        // 调大单路由最大并发连接数（默认只有 2，不调大客户端自己会排队）
        PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager();
        cm.setMaxTotal(200);
        cm.setDefaultMaxPerRoute(200);

        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(cm)
                .build()) {

            CountDownLatch latch = new CountDownLatch(NUM_THREADS);
            long startTime = System.currentTimeMillis();

            for (int i = 0; i < NUM_THREADS; i++) {
                new Thread(() -> {
                    try (CloseableHttpResponse response = client.execute(new HttpGet(URL))) {
                        EntityUtils.consume(response.getEntity());
                    } catch (Exception e) {
                        System.err.println("Request failed: " + e.getMessage());
                    } finally {
                        latch.countDown();
                    }
                }).start();
            }

            latch.await();
            long totalTime = System.currentTimeMillis() - startTime;
            double throughput = (NUM_THREADS * 1000.0) / totalTime;

            System.out.println("Total requests: " + NUM_THREADS);
            System.out.println("Total wall time: " + totalTime + " ms");
            System.out.printf("Throughput: %.2f req/sec%n", throughput);
        }
    }
}