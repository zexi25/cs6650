package socketexamples;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;

public class UDPClientMultithreaded {
    private static final String HOST = "localhost";
    private static final int PORT = 12032;
    private static final int MAX_THREADS = 50;
    private static final int NUM_ITERATIONS = 1000;

    public static void main(String[] args) throws InterruptedException, BrokenBarrierException {
        CyclicBarrier barrier = new CyclicBarrier(MAX_THREADS + 1);
        long startTime = System.currentTimeMillis();

        for (int i = 0; i < MAX_THREADS; i++) {
            new Thread(() -> {
                long clientID = Thread.currentThread().getId();
                byte[] receiveBuffer = new byte[1024];

                // 每个线程只需创建一个 DatagramSocket 即可复用发包，无需像 TCP 每次握手
                try (DatagramSocket socket = new DatagramSocket()) {
                    socket.setSoTimeout(2000); // 防止丢包导致无限阻塞
                    InetAddress address = InetAddress.getByName(HOST);

                    for (int j = 0; j < NUM_ITERATIONS; j++) {
                        String msg = "Client ID is " + clientID;
                        byte[] sendBytes = msg.getBytes();

                        DatagramPacket sendPacket = new DatagramPacket(sendBytes, sendBytes.length, address, PORT);
                        socket.send(sendPacket);

                        DatagramPacket receivePacket = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                        socket.receive(receivePacket);
                    }
                } catch (IOException e) {
                    System.err.println("UDP error on thread " + clientID + ": " + e.getMessage());
                } finally {
                    try {
                        barrier.await();
                    } catch (InterruptedException | BrokenBarrierException e) {
                        e.printStackTrace();
                    }
                }
            }).start();
        }

        barrier.await();
        long endTime = System.currentTimeMillis();
        System.out.println("UDP Terminating ....");
        System.out.println("UDP Total wall time: " + (endTime - startTime) + " ms");
    }
}