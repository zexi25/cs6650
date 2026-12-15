import com.rabbitmq.client.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

public class RPCClient implements AutoCloseable {
    private final Connection connection;
    private final Channel channel;
    private final String requestQueueName = "rpc_queue";
    private final String replyQueueName;
    private final Map<String, CompletableFuture<String>> pendingRequests = new ConcurrentHashMap<>();

    public RPCClient() throws IOException, TimeoutException {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost("localhost");

        connection = factory.newConnection();
        channel = connection.createChannel();
        // 声明独占的匿名回调队列
        replyQueueName = channel.queueDeclare().getQueue();

        // 在构造函数中启动单一消费者监听所有回调，按 correlationId 路由
        channel.basicConsume(replyQueueName, true, (consumerTag, delivery) -> {
            String corrId = delivery.getProperties().getCorrelationId();
            CompletableFuture<String> future = pendingRequests.remove(corrId);
            if (future != null) {
                future.complete(new String(delivery.getBody(), StandardCharsets.UTF_8));
            }
        }, consumerTag -> {});
    }

    public String call(String message, long timeoutMs) throws Exception {
        // 1. 检测是否有活跃 Server 正在监听队列，避免盲目等待
        if (channel.consumerCount(requestQueueName) == 0) {
            throw new IllegalStateException("No active RPC servers available on queue: " + requestQueueName);
        }

        final String corrId = UUID.randomUUID().toString();
        CompletableFuture<String> responseFuture = new CompletableFuture<>();
        pendingRequests.put(corrId, responseFuture);

        AMQP.BasicProperties props = new AMQP.BasicProperties
                .Builder()
                .correlationId(corrId)
                .replyTo(replyQueueName)
                .expiration(String.valueOf(timeoutMs)) // 消息级 TTL，超时未消费自动过期
                .build();

        channel.basicPublish("", requestQueueName, props, message.getBytes(StandardCharsets.UTF_8));

        try {
            // 2. 设置严格 RPC 超时
            String rawResult = responseFuture.get(timeoutMs, TimeUnit.MILLISECONDS);

            // 3. 解析 Server 转发的异常
            if (rawResult.startsWith("ERROR:")) {
                throw new RuntimeException("Server RPC Exception -> " + rawResult.substring(6));
            }
            return rawResult.substring(3); // 去掉 "OK:" 前缀
        } catch (TimeoutException e) {
            throw new TimeoutException("RPC request timed out after " + timeoutMs + " ms for input: " + message);
        } finally {
            // 4. 无论成功、超时还是异常，确保清理 Map 防止内存泄漏
            pendingRequests.remove(corrId);
        }
    }

    @Override
    public void close() throws IOException {
        connection.close();
    }

    public static void main(String[] argv) {
        try (RPCClient fibonacciRpc = new RPCClient()) {
            // 测试 1：正常合法请求
            try {
                System.out.println(" [x] Requesting fib(10)");
                System.out.println(" [.] Got '" + fibonacciRpc.call("10", 3000) + "'");
            } catch (Exception e) {
                System.err.println(" [!] Test 1 failed: " + e.getMessage());
            }

            // 测试 2：边界校验（n > 40）
            try {
                System.out.println(" [x] Requesting fib(50)");
                System.out.println(" [.] Got '" + fibonacciRpc.call("50", 3000) + "'");
            } catch (Exception e) {
                System.err.println(" [!] Test 2 caught expected error: " + e.getMessage());
            }

            // 测试 3：非法类型（Server 异常转发）
            try {
                System.out.println(" [x] Requesting fib(abc)");
                System.out.println(" [.] Got '" + fibonacciRpc.call("abc", 3000) + "'");
            } catch (Exception e) {
                System.err.println(" [!] Test 3 caught expected error: " + e.getMessage());
            }

            // 测试 4：超时控制（fib(40) 递归计算耗时通常 > 300ms，设置 50ms 超时触发 TimeoutException）
            try {
                System.out.println(" [x] Requesting fib(40) with 50ms timeout");
                System.out.println(" [.] Got '" + fibonacciRpc.call("40", 50) + "'");
            } catch (TimeoutException e) {
                System.err.println(" [!] Test 4 caught expected timeout: " + e.getMessage());
            } catch (Exception e) {
                System.err.println(" [!] Test 4 caught unexpected error: " + e.getMessage());
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}