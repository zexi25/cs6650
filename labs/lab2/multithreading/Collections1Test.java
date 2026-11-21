import java.util.ArrayList;
import java.util.List;
import java.util.Vector;

public class Collections1Test {
    public static void testAdd(int numElements) {
        System.out.println("=== Elements: " + numElements + " ===");

        // 1. Vector (synchronized)
        List<Integer> vector = new Vector<>();
        long startVector = System.nanoTime();
        for (int i = 0; i < numElements; i++) {
            vector.add(i);
        }
        long endVector = System.nanoTime();
        System.out.printf("Vector    duration: %.3f ms%n", (endVector - startVector) / 1_000_000.0);

        // 2. ArrayList (non-synchronized)
        List<Integer> arrayList = new ArrayList<>();
        long startArrayList = System.nanoTime();
        for (int i = 0; i < numElements; i++) {
            arrayList.add(i);
        }
        long endArrayList = System.nanoTime();
        System.out.printf("ArrayList duration: %.3f ms%n%n", (endArrayList - startArrayList) / 1_000_000.0);
    }

    public static void main(String[] args) {
        // 先跑一次预热 JVM JIT，再取正式结果
        testAdd(100_000);
        testAdd(1_000_000);
    }
}