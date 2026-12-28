
package fsft.wikipedia;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Put your own tests for Task 3 (WikiMediator) in this class.
 *
 * <p><b>Warning: write black-box tests.</b> Your tests will be run against
 * buggy implementations, so a test should fail only when an implementation
 * violates the assignment description. Do not expect any behaviour that the
 * description does not specify: a test that depends on unspecified behaviour
 * is a poor black-box test, and it can fail a correct implementation. If the
 * description is unclear about something, ask on Piazza instead of assuming.
 */
public class Task3BlackBoxTests {

    private static final Duration LONG_WINDOW =
            Duration.ofDays(1);

    @Test
    public void testSearchLimit() {

        WikiMediator mediator = new WikiMediator();

        List<String> results =
                mediator.search("Canada", 3);

        assertFalse(results.isEmpty());

        assertTrue(results.size() <= 3);

        for (String title : results) {

            assertNotNull(title);
            assertFalse(title.isBlank());
        }
    }

    @Test
    public void testGetPage() {

        WikiMediator mediator = new WikiMediator();

        String page = mediator.getPage("Canada");

        assertNotNull(page);
        assertFalse(page.isBlank());
        assertTrue(page.contains("Canada"));
    }

    @Test
    public void testEmptyZeitgeist() {

        WikiMediator mediator = new WikiMediator();

        assertTrue(
                mediator.zeitgeist(LONG_WINDOW, 10)
                        .isEmpty());
    }

    @Test
    public void testZeitgeistFrequencyAndLimit() {

        WikiMediator mediator = new WikiMediator();

        mediator.search("Canada", 1);

        mediator.getPage("Canada");
        mediator.getPage("Canada");

        mediator.search("Vancouver", 1);

        List<String> results =
                mediator.zeitgeist(LONG_WINDOW, 10);

        assertEquals(
                List.of("Canada", "Vancouver"),
                results);

        assertEquals(
                List.of("Canada"),
                mediator.zeitgeist(LONG_WINDOW, 1));

        assertEquals(7, mediator.peakLoad(LONG_WINDOW));
    }

    @Test
    public void testZeitgeistEqualFrequency() {

        WikiMediator mediator = new WikiMediator();

        mediator.search("Canada", 1);
        mediator.search("Vancouver", 1);

        List<String> results =
                mediator.zeitgeist(LONG_WINDOW, 10);

        assertEquals(2, results.size());

        assertEquals(
                Set.of("Canada", "Vancouver"),
                new HashSet<>(results));
    }

    @Test
    public void testZeitgeistTimeWindow()
            throws InterruptedException {

        WikiMediator mediator = new WikiMediator();

        mediator.search("Canada", 1);

        Thread.sleep(500);

        assertTrue(
                mediator.zeitgeist(
                                Duration.ofMillis(200), 10)
                        .isEmpty());

        assertEquals(
                List.of("Canada"),
                mediator.zeitgeist(LONG_WINDOW, 10));
    }

    @Test
    public void testZeitgeistExcludesStatisticsRequests() {

        WikiMediator mediator = new WikiMediator();

        mediator.zeitgeist(LONG_WINDOW, 10);

        mediator.peakLoad(LONG_WINDOW);

        mediator.zeitgeist(LONG_WINDOW, 10);

        assertTrue(
                mediator.zeitgeist(LONG_WINDOW, 10)
                        .isEmpty());
    }

    @Test
    public void testPeakLoadIncludesItself() {

        WikiMediator mediator = new WikiMediator();

        assertEquals(1, mediator.peakLoad(LONG_WINDOW));

        assertEquals(2, mediator.peakLoad(LONG_WINDOW));

        assertEquals(3, mediator.peakLoad(LONG_WINDOW));
    }

    @Test
    public void testPeakLoadIncludesAllMethods() {

        WikiMediator mediator = new WikiMediator();

        mediator.search("Canada", 1);

        mediator.getPage("Canada");

        mediator.zeitgeist(LONG_WINDOW, 5);

        assertEquals(4, mediator.peakLoad(LONG_WINDOW));

        assertEquals(5, mediator.peakLoad(LONG_WINDOW));
    }

    @Test
    public void testHistoricalPeakLoad()
            throws InterruptedException {

        WikiMediator mediator = new WikiMediator();

        Duration window = Duration.ofSeconds(2);

        for (int i = 0; i < 5; i++) {

            mediator.zeitgeist(window, 5);
        }

        assertEquals(6, mediator.peakLoad(window));

        Thread.sleep(2300);

        assertEquals(6, mediator.peakLoad(window));
    }

    @Test
    public void testIndependentMediatorInstances() {

        WikiMediator first = new WikiMediator();

        WikiMediator second = new WikiMediator();

        assertEquals(1, first.peakLoad(LONG_WINDOW));

        assertEquals(2, first.peakLoad(LONG_WINDOW));

        assertEquals(1, second.peakLoad(LONG_WINDOW));

        assertEquals(3, first.peakLoad(LONG_WINDOW));
    }

    @Test
    public void testConcurrentRequestHistory()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        int threadCount = 8;
        int requestsPerThread = 20;

        ExecutorService executor =
                Executors.newFixedThreadPool(threadCount);

        CountDownLatch ready =
                new CountDownLatch(threadCount);

        CountDownLatch start =
                new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();

        try {

            for (int i = 0; i < threadCount; i++) {

                futures.add(executor.submit(() -> {

                    ready.countDown();

                    start.await();

                    for (int j = 0;
                         j < requestsPerThread; j++) {

                        if (j % 2 == 0) {

                            mediator.zeitgeist(
                                    LONG_WINDOW, 5);

                        } else {

                            mediator.peakLoad(LONG_WINDOW);
                        }
                    }

                    return null;
                }));
            }

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS));

            start.countDown();

            for (Future<?> future : futures) {

                future.get(10, TimeUnit.SECONDS);
            }

            int expected =
                    threadCount * requestsPerThread + 1;

            assertEquals(
                    expected,
                    mediator.peakLoad(LONG_WINDOW));

        } finally {

            start.countDown();

            executor.shutdownNow();
        }
    }
}
