import java.util.ArrayList;
import java.util.List;

public class CounterTest {
    private int count = 0;

    public synchronized void increment() {
        count++;
    }

    public int getCount() {
        return count;
    }

    public static void runExperiment(int numThreads) throws InterruptedException {
        CounterTest counter = new CounterTest();
        List<Thread> threads = new ArrayList<>(numThreads);

        long startTime = System.currentTimeMillis();

        for (int i = 0; i < numThreads; i++) {
            Thread t = new Thread(() -> {
                for (int j = 0; j < 10; j++) {
                    counter.increment();
                }
            });
            threads.add(t);
            t.start();
        }

        for (Thread t : threads) {
            t.join();
        }

        long endTime = System.currentTimeMillis();
        System.out.printf("Threads: %-7d | Final Count: %-7d | Duration: %d ms%n",
                numThreads, counter.getCount(), (endTime - startTime));
    }

    public static void main(String[] args) throws InterruptedException {
        int[] threadCounts = {1, 1000, 10000};
        for (int n : threadCounts) {
            runExperiment(n);
        }
    }
}