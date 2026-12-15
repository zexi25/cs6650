import com.rabbitmq.client.*;
import java.nio.charset.StandardCharsets;

public class RPCServer {
    private static final String RPC_QUEUE_NAME = "rpc_queue";
    private static final int MIN_N = 0;
    private static final int MAX_N = 40; // 防止 O(2^n) 递归耗尽 CPU

    private static int fib(int n) {
        if (n == 0) return 0;
        if (n == 1) return 1;
        return fib(n - 1) + fib(n - 2);
    }

    public static void main(String[] argv) throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost("localhost");

        Connection connection = factory.newConnection();
        Channel channel = connection.createChannel();
        channel.queueDeclare(RPC_QUEUE_NAME, true, false, false, null);
        channel.queuePurge(RPC_QUEUE_NAME);
        channel.basicQos(1); // 公平分发：每次只处理一条未确认消息

        System.out.println(" [x] Awaiting RPC requests");

        DeliverCallback deliverCallback = (consumerTag, delivery) -> {
            AMQP.BasicProperties replyProps = new AMQP.BasicProperties
                    .Builder()
                    .correlationId(delivery.getProperties().getCorrelationId())
                    .build();

            String response = "ERROR:Unhandled failure";
            try {
                String message = new String(delivery.getBody(), StandardCharsets.UTF_8).trim();

                // 1. 类型校验
                int n = Integer.parseInt(message);

                // 2. 边界校验
                if (n < MIN_N || n > MAX_N) {
                    throw new IllegalArgumentException("Input out of bounds [" + MIN_N + ", " + MAX_N + "]: " + n);
                }

                System.out.println(" [.] fib(" + n + ")");
                response = "OK:" + fib(n);

            } catch (NumberFormatException e) {
                // 3. 异常捕获并构造错误响应转发给 Client
                response = "ERROR:Invalid integer format";
                System.err.println(" [!] Rejected malformed input: " + e.getMessage());
            } catch (IllegalArgumentException e) {
                response = "ERROR:" + e.getMessage();
                System.err.println(" [!] Rejected out-of-bounds input: " + e.getMessage());
            } catch (Exception e) {
                response = "ERROR:Internal server error - " + e.getMessage();
                System.err.println(" [!] Unexpected error: " + e.getMessage());
            } finally {
                // 仅当客户端提供了 replyTo 时才发送回调
                String replyTo = delivery.getProperties().getReplyTo();
                if (replyTo != null && !replyTo.isEmpty()) {
                    channel.basicPublish("", replyTo, replyProps, response.getBytes(StandardCharsets.UTF_8));
                }
                // 无论成功或业务报错，都 Ack 移除消息，避免毒丸消息死循环
                channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
            }
        };

        channel.basicConsume(RPC_QUEUE_NAME, false, deliverCallback, consumerTag -> {});
    }
}