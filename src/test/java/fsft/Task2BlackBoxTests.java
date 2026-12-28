
package fsft;

import fsft.fsftbuffer.Bufferable;
import fsft.fsftbuffer.FSFTBuffer;
import fsft.fsftbuffer.NotInBufferException;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Put your own tests for Task 2 (thread-safe FSFTBuffer) in this class.
 *
 * <p><b>Warning: write black-box tests.</b> Your tests will be run against
 * buggy implementations, so a test should fail only when an implementation
 * violates the assignment description. Do not expect any behaviour that the
 * description does not specify: a test that depends on unspecified behaviour
 * is a poor black-box test, and it can fail a correct implementation. If the
 * description is unclear about something, ask on Piazza instead of assuming.
 */
public class Task2BlackBoxTests {

    private static final int WAIT_TIMEOUT_SECONDS = 10;
    private static final int LARGE_BUFFER_CAPACITY = 400;
    private static final int FRESHNESS_SECONDS = 5;
    private static final int THREAD_COUNT = 8;
    private static final int INSERTIONS_PER_THREAD = 50;
    private static final int BUFFER_CAPACITY = 10;
    private static final int OPERATIONS_PER_THREAD = 100;
    private static final int SMALL_BUFFER_CAPACITY = 5;

    private static class TestItem implements Bufferable {

        private final String id;

        private TestItem(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }
    }

    /**
     * Run operations concurrently and propagate worker failures.
     */
    private void runConcurrently(
            int threadCount, Runnable operation)
            throws Exception {

        ExecutorService executor =
                Executors.newFixedThreadPool(threadCount);

        CountDownLatch ready =
                new CountDownLatch(threadCount);

        CountDownLatch start = new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();

        try {

            for (int i = 0; i < threadCount; i++) {

                futures.add(executor.submit(() -> {

                    ready.countDown();

                    try {

                        start.await();

                        operation.run();

                    } catch (InterruptedException e) {

                        Thread.currentThread().interrupt();

                        throw new AssertionError(e);
                    }
                }));
            }

            assertTrue(ready.await(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS));

            start.countDown();

            for (Future<?> future : futures) {

                future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }

        } finally {

            start.countDown();

            executor.shutdownNow();
        }
    }

    @Test
    public void testConcurrentPutWithoutEviction()
            throws Exception {

        int total = LARGE_BUFFER_CAPACITY;

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(
                        total, Duration.ofMinutes(FRESHNESS_SECONDS));

        AtomicInteger next = new AtomicInteger();

        runConcurrently(THREAD_COUNT, () -> {

            for (int i = 0; i < INSERTIONS_PER_THREAD; i++) {

                String id = "Item-" + next.getAndIncrement();

                assertTrue(buffer.put(new TestItem(id)));
            }
        });

        for (int i = 0; i < total; i++) {

            String id = "Item-" + i;

            assertEquals(id, buffer.get(id).id());
        }
    }

    @Test
    public void testConcurrentCapacityLimit()
            throws Exception {

        int capacity = BUFFER_CAPACITY;
        int threadCount = THREAD_COUNT;
        int itemsPerThread = INSERTIONS_PER_THREAD;

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(
                        capacity, Duration.ofMinutes(FRESHNESS_SECONDS));

        List<String> ids = new ArrayList<>();

        for (int i = 0; i < threadCount * itemsPerThread; i++) {

            ids.add("Item-" + i);
        }

        AtomicInteger next = new AtomicInteger();

        runConcurrently(threadCount, () -> {

            for (int i = 0; i < itemsPerThread; i++) {

                int index = next.getAndIncrement();

                assertTrue(buffer.put(
                        new TestItem(ids.get(index))));
            }
        });

        int remaining = 0;

        for (String id : ids) {

            try {

                assertEquals(id, buffer.get(id).id());

                remaining++;

            } catch (NotInBufferException e) {

                // The item was evicted.
            }
        }

        assertEquals(capacity, remaining);
    }

    @Test
    public void testConcurrentGet() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMinutes(FRESHNESS_SECONDS));

        TestItem item = new TestItem("A");

        buffer.put(item);

        runConcurrently(THREAD_COUNT, () -> {

            for (int i = 0; i < OPERATIONS_PER_THREAD; i++) {

                try {

                    assertSame(item, buffer.get("A"));

                } catch (NotInBufferException e) {

                    throw new AssertionError(e);
                }
            }
        });
    }

    @Test
    public void testConcurrentTouch() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMinutes(FRESHNESS_SECONDS));

        TestItem item = new TestItem("A");

        buffer.put(item);

        runConcurrently(THREAD_COUNT, () -> {

            for (int i = 0; i < OPERATIONS_PER_THREAD; i++) {

                assertTrue(buffer.touch("A"));
            }
        });

        assertSame(item, buffer.get("A"));
    }

    @Test
    public void testConcurrentReplacement()
            throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMinutes(FRESHNESS_SECONDS));

        TestItem b = new TestItem("B");

        buffer.put(new TestItem("A"));
        buffer.put(b);

        runConcurrently(THREAD_COUNT, () -> {

            for (int i = 0; i < OPERATIONS_PER_THREAD; i++) {

                assertTrue(buffer.put(new TestItem("A")));
            }
        });

        assertEquals("A", buffer.get("A").id());

        assertSame(b, buffer.get("B"));
    }

    @Test
    public void testConcurrentMixedOperations()
            throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(BUFFER_CAPACITY, Duration.ofMinutes(FRESHNESS_SECONDS));

        for (int i = 0; i < BUFFER_CAPACITY; i++) {

            buffer.put(new TestItem("Item-" + i));
        }

        runConcurrently(THREAD_COUNT, () -> {

            for (int i = 0; i < OPERATIONS_PER_THREAD; i++) {

                String id = "Item-" + (i % BUFFER_CAPACITY);

                assertTrue(buffer.put(new TestItem(id)));

                assertTrue(buffer.touch(id));

                try {

                    assertEquals(id, buffer.get(id).id());

                } catch (NotInBufferException e) {

                    throw new AssertionError(e);
                }
            }
        });

        for (int i = 0; i < BUFFER_CAPACITY; i++) {

            String id = "Item-" + i;

            assertEquals(id, buffer.get(id).id());
        }
    }

    @Test
    public void testConcurrentMissingItems()
            throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(SMALL_BUFFER_CAPACITY, Duration.ofMinutes(FRESHNESS_SECONDS));

        runConcurrently(THREAD_COUNT, () -> {

            for (int i = 0; i < INSERTIONS_PER_THREAD; i++) {

                assertFalse(buffer.touch("missing"));

                assertThrows(
                        NotInBufferException.class,
                        () -> buffer.get("missing"));
            }
        });
    }
}
