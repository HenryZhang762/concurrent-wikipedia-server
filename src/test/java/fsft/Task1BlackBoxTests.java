
package fsft;

import fsft.fsftbuffer.Bufferable;
import fsft.fsftbuffer.FSFTBuffer;
import fsft.fsftbuffer.NotInBufferException;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Put your own tests for Task 1 (FSFTBuffer) in this class.
 *
 * <p><b>Warning: write black-box tests.</b> Your tests will be run against
 * buggy implementations, so a test should fail only when an implementation
 * violates the assignment description. Do not expect any behaviour that the
 * description does not specify: a test that depends on unspecified behaviour
 * is a poor black-box test, and it can fail a correct implementation. If the
 * description is unclear about something, ask on Piazza instead of assuming.
 */
public class Task1BlackBoxTests {

    private static final int BUFFER_CAPACITY = 3;
    private static final int STANDARD_TIMEOUT_SECONDS = 10;
    private static final int LRU_WAIT_MS = 20;
    private static final int SHORT_TIMEOUT_MS = 200;
    private static final int EXPIRATION_WAIT_MS = 350;
    private static final int TIMED_TEST_TIMEOUT_MS = 1200;
    private static final int TIMED_TEST_WAIT_MS = 700;
    private static final int STALE_ENTRY_TIMEOUT_MS = 1500;
    private static final int STALE_ENTRY_WAIT_MS = 900;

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

    @Test
    public void testPutAndGet() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(BUFFER_CAPACITY, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        TestItem a = new TestItem("A");
        TestItem b = new TestItem("B");

        assertTrue(buffer.put(a));
        assertTrue(buffer.put(b));

        assertSame(a, buffer.get("A"));
        assertSame(b, buffer.get("B"));
    }

    @Test
    public void testMissingItem() {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("missing"));

        assertFalse(buffer.touch("missing"));
    }

    @Test
    public void testReplaceExistingItem() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        TestItem original = new TestItem("A");
        TestItem replacement = new TestItem("A");
        TestItem b = new TestItem("B");

        buffer.put(original);
        buffer.put(b);

        assertTrue(buffer.put(replacement));

        assertSame(replacement, buffer.get("A"));
        assertSame(b, buffer.get("B"));
    }

    @Test
    public void testLRUEviction() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        buffer.put(new TestItem("A"));

        Thread.sleep(LRU_WAIT_MS);

        buffer.put(new TestItem("B"));

        Thread.sleep(LRU_WAIT_MS);

        buffer.put(new TestItem("C"));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("A"));

        assertNotNull(buffer.get("B"));
        assertNotNull(buffer.get("C"));
    }

    @Test
    public void testGetUpdatesLRU() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        buffer.put(new TestItem("A"));

        Thread.sleep(LRU_WAIT_MS);

        buffer.put(new TestItem("B"));

        Thread.sleep(LRU_WAIT_MS);

        buffer.get("A");

        buffer.put(new TestItem("C"));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("B"));

        assertNotNull(buffer.get("A"));
        assertNotNull(buffer.get("C"));
    }

    @Test
    public void testExpiredItem() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMillis(SHORT_TIMEOUT_MS));

        buffer.put(new TestItem("A"));

        Thread.sleep(EXPIRATION_WAIT_MS);

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("A"));

        assertFalse(buffer.touch("A"));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("A"));
    }

    @Test
    public void testTouchExtendsTimeout() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMillis(TIMED_TEST_TIMEOUT_MS));

        TestItem a = new TestItem("A");

        buffer.put(a);

        Thread.sleep(TIMED_TEST_WAIT_MS);

        assertTrue(buffer.touch("A"));

        Thread.sleep(TIMED_TEST_WAIT_MS);

        assertSame(a, buffer.get("A"));
    }

    @Test
    public void testTouchDoesNotUpdateLRU() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        buffer.put(new TestItem("A"));

        Thread.sleep(LRU_WAIT_MS);

        buffer.put(new TestItem("B"));

        Thread.sleep(LRU_WAIT_MS);

        assertTrue(buffer.touch("A"));

        buffer.put(new TestItem("C"));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("A"));

        assertNotNull(buffer.get("B"));
        assertNotNull(buffer.get("C"));
    }

    @Test
    public void testGetDoesNotExtendTimeout() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMillis(TIMED_TEST_TIMEOUT_MS));

        buffer.put(new TestItem("A"));

        Thread.sleep(TIMED_TEST_WAIT_MS);

        assertNotNull(buffer.get("A"));

        Thread.sleep(TIMED_TEST_WAIT_MS);

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("A"));
    }

    @Test
    public void testExpiredItemsDoNotOccupySpace()
            throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMillis(STALE_ENTRY_TIMEOUT_MS));

        buffer.put(new TestItem("A"));
        buffer.put(new TestItem("B"));

        Thread.sleep(STALE_ENTRY_WAIT_MS);

        assertTrue(buffer.touch("A"));

        buffer.get("B");

        Thread.sleep(STALE_ENTRY_WAIT_MS);

        buffer.put(new TestItem("C"));

        assertNotNull(buffer.get("A"));
        assertNotNull(buffer.get("C"));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("B"));
    }

    @Test
    public void testReplacementResetsTimeout()
            throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofMillis(TIMED_TEST_TIMEOUT_MS));

        TestItem original = new TestItem("A");
        TestItem replacement = new TestItem("A");

        buffer.put(original);

        Thread.sleep(TIMED_TEST_WAIT_MS);

        buffer.put(replacement);

        Thread.sleep(TIMED_TEST_WAIT_MS);

        assertSame(replacement, buffer.get("A"));
    }

    @Test
    public void testReplacementUpdatesLRU()
            throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(2, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        buffer.put(new TestItem("A"));

        Thread.sleep(LRU_WAIT_MS);

        buffer.put(new TestItem("B"));

        Thread.sleep(LRU_WAIT_MS);

        TestItem replacement = new TestItem("A");

        buffer.put(replacement);

        Thread.sleep(LRU_WAIT_MS);

        buffer.put(new TestItem("C"));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("B"));

        assertSame(replacement, buffer.get("A"));
        assertNotNull(buffer.get("C"));
    }

    @Test
    public void testCapacityOne() throws Exception {

        FSFTBuffer<TestItem> buffer =
                new FSFTBuffer<>(1, Duration.ofSeconds(STANDARD_TIMEOUT_SECONDS));

        buffer.put(new TestItem("A"));
        buffer.put(new TestItem("B"));

        assertThrows(
                NotInBufferException.class,
                () -> buffer.get("A"));

        assertNotNull(buffer.get("B"));
    }
}
