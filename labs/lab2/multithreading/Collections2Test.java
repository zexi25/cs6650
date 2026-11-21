import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Collections2Test {
    private static final int NUM_ELEMENTS = 100_000;
    private static final int NUM_THREADS = 100;

    // Part A: 单线程测试
    public static void runSingleThreadTest() {
        System.out.println("=== Single Thread (" + NUM_ELEMENTS + " elements) ===");

        Map<Integer, Integer> hashtable = new Hashtable<>();
        long t1 = System.nanoTime();
        for (int i = 0; i < NUM_ELEMENTS; i++) hashtable.put(i, i);
        System.out.printf("Hashtable         : %.3f ms%n", (System.nanoTime() - t1) / 1_000_000.0);

        Map<Integer, Integer> hashMap = new HashMap<>();
        long t2 = System.nanoTime();
        for (int i = 0; i < NUM_ELEMENTS; i++) hashMap.put(i, i);
        System.out.printf("HashMap           : %.3f ms%n", (System.nanoTime() - t2) / 1_000_000.0);

        Map<Integer, Integer> concurrentMap = new ConcurrentHashMap<>();
        long t3 = System.nanoTime();
        for (int i = 0; i < NUM_ELEMENTS; i++) concurrentMap.put(i, i);
        System.out.printf("ConcurrentHashMap : %.3f ms%n%n", (System.nanoTime() - t3) / 1_000_000.0);
    }

    // Part B: 100 线程并发测试
    public static void runMultiThreadTest(String name, Map<Integer, Integer> map) throws InterruptedException {
        List<Thread> threads = new ArrayList<>(NUM_THREADS);
        int itemsPerThread = NUM_ELEMENTS / NUM_THREADS;

        long start = System.nanoTime();
        for (int t = 0; t < NUM_THREADS; t++) {
            final int threadIndex = t;
            Thread thread = new Thread(() -> {
                int base = threadIndex * itemsPerThread;
                for (int i = 0; i < itemsPerThread; i++) {
                    map.put(base + i, i);
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        long end = System.nanoTime();
        System.out.printf("%-28s | Size: %d | Duration: %.3f ms%n",
                name, map.size(), (end - start) / 1_000_000.0);
    }

    public static void main(String[] args) throws InterruptedException {
        runSingleThreadTest();

        System.out.println("=== Multi-Threaded (" + NUM_THREADS + " threads, total " + NUM_ELEMENTS + " elements) ===");
        runMultiThreadTest("Hashtable", new Hashtable<>());
        runMultiThreadTest("Collections.synchronizedMap", Collections.synchronizedMap(new HashMap<>()));
        runMultiThreadTest("ConcurrentHashMap", new ConcurrentHashMap<>());
    }
}
