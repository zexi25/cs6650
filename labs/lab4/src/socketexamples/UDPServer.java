package socketexamples;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

public class UDPServer {
    private static final int PORT = 12032;

    public static void main(String[] args) {
        byte[] buffer = new byte[1024];
        System.out.println("UDP Server listening on port " + PORT);

        try (DatagramSocket socket = new DatagramSocket(PORT)) {
            while (true) {
                DatagramPacket requestPacket = new DatagramPacket(buffer, buffer.length);
                socket.receive(requestPacket); // 阻塞接收数据包

                String received = new String(requestPacket.getData(), 0, requestPacket.getLength());
                String reply = "Echo: " + received;
                byte[] replyBytes = reply.getBytes();

                // 从收到的 packet 中提取发送方的 IP 和端口并回发
                InetAddress clientAddress = requestPacket.getAddress();
                int clientPort = requestPacket.getPort();
                DatagramPacket replyPacket = new DatagramPacket(replyBytes, replyBytes.length, clientAddress, clientPort);
                socket.send(replyPacket);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}