import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

public class FileAccessTest {
    private static final int NUM_THREADS = 500;

    // 方案 1：每生成一条字符串立刻加锁写入文件
    public static long runApproach1(String filename, int linesPerThread) throws IOException, InterruptedException {
        long startTime = System.currentTimeMillis();
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(filename))) {
            List<Thread> threads = new ArrayList<>(NUM_THREADS);
            for (int i = 0; i < NUM_THREADS; i++) {
                Thread t = new Thread(() -> {
                    long tid = Thread.currentThread().getId();
                    for (int n = 0; n < linesPerThread; n++) {
                        String line = System.currentTimeMillis() + ", " + tid + ", " + n + "\n";
                        synchronized (writer) {
                            try {
                                writer.write(line);
                            } catch (IOException e) {
                                e.printStackTrace();
                            }
                        }
                    }
                });
                threads.add(t);
                t.start();
            }
            for (Thread t : threads) {
                t.join();
            }
        } // 自动 flush 并 close
        return System.currentTimeMillis() - startTime;
    }

    // 方案 2：每个线程本地 StringBuilder 攒够所有行，结束前一次性加锁写入
    public static long runApproach2(String filename, int linesPerThread) throws IOException, InterruptedException {
        long startTime = System.currentTimeMillis();
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(filename))) {
            List<Thread> threads = new ArrayList<>(NUM_THREADS);
            for (int i = 0; i < NUM_THREADS; i++) {
                Thread t = new Thread(() -> {
                    long tid = Thread.currentThread().getId();
                    StringBuilder sb = new StringBuilder(linesPerThread * 32);
                    for (int n = 0; n < linesPerThread; n++) {
                        sb.append(System.currentTimeMillis())
                                .append(", ")
                                .append(tid)
                                .append(", ")
                                .append(n)
                                .append("\n");
                    }
                    synchronized (writer) {
                        try {
                            writer.write(sb.toString());
                        } catch (IOException e) {
                            e.printStackTrace();
                        }
                    }
                });
                threads.add(t);
                t.start();
            }
            for (Thread t : threads) {
                t.join();
            }
        }
        return System.currentTimeMillis() - startTime;
    }

    // 方案 3：所有线程写入共享集合，主线程等所有线程结束后统一写文件
    public static long runApproach3(String filename, int linesPerThread, boolean sortByTimestamp)
            throws IOException, InterruptedException {
        long startTime = System.currentTimeMillis();
        ConcurrentLinkedQueue<String> sharedQueue = new ConcurrentLinkedQueue<>();
        List<Thread> threads = new ArrayList<>(NUM_THREADS);

        for (int i = 0; i < NUM_THREADS; i++) {
            Thread t = new Thread(() -> {
                long tid = Thread.currentThread().getId();
                for (int n = 0; n < linesPerThread; n++) {
                    sharedQueue.add(System.currentTimeMillis() + ", " + tid + ", " + n);
                }
            });
            threads.add(t);
            t.start();
        }

        for (Thread t : threads) {
            t.join();
        }

        // Extension 3: 若需要按时间戳升序写入，直接对集合字符串排序（时间戳在行首）
        List<String> lines = new ArrayList<>(sharedQueue);
        if (sortByTimestamp) {
            Collections.sort(lines);
        }

        try (BufferedWriter writer = new BufferedWriter(new FileWriter(filename))) {
            for (String line : lines) {
                writer.write(line);
                writer.newLine();
            }
        }
        return System.currentTimeMillis() - startTime;
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int[] lineCounts = {1000, 2000, 5000}; // 涵盖基础要求 1000 以及 Extension 1 扩展测试
        for (int lines : lineCounts) {
            System.out.println("=== 500 Threads x " + lines + " lines ===");
            long t1 = runApproach1("approach1.txt", lines);
            long t2 = runApproach2("approach2.txt", lines);
            long t3 = runApproach3("approach3.txt", lines, false);

            System.out.printf("Approach 1 (Write per line)      : %d ms%n", t1);
            System.out.printf("Approach 2 (Batch per thread)    : %d ms%n", t2);
            System.out.printf("Approach 3 (Shared queue + main) : %d ms%n%n", t3);
        }

        // 清理生成的临时测试文件
        new File("approach1.txt").delete();
        new File("approach2.txt").delete();
        new File("approach3.txt").delete();
    }
}