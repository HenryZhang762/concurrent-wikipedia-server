
package fsft.fsftbuffer;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * A thread-safe fixed-size buffer that stores objects for a limited
 * freshness duration and uses least-recently-used eviction.
 *
 * <p>Each object is identified by its unique identifier. Fresh objects
 * can be retrieved or refreshed, whereas stale objects are treated
 * as absent from the buffer.
 *
 * @param <B> the type of object stored in the buffer
 */
public class FSFTBuffer<B extends Bufferable> {

    private final int capacity;
    private final Duration timeout;
    private final Map<String, Entry<B>> buffer;

    /*
     * Abstraction Function (AF):
     *
     * The abstract buffer consists of all fresh objects represented
     * by entries in the map.
     *
     * Each map key identifies its associated object.
     * Each entry stores the object, its last-used time, and its
     * absolute timeout time.
     *
     * At time t, an entry represents an accessible object exactly
     * when t is not after its timeout time.
     *
     * Stale entries are not part of the abstract buffer, even if
     * they remain in the underlying map.
     *
     * The capacity is the maximum number of fresh objects that can
     * be retained. The timeout is the freshness duration.
     */

    /*
     * Representation Invariant (RI):
     *
     * - capacity > 0.
     * - timeout is non-null and non-negative.
     * - buffer is non-null.
     * - buffer.size() <= capacity.
     * - All keys and entries in buffer are non-null.
     * - Every entry contains a non-null object.
     * - Each map key equals the identifier of its associated object.
     * - Every entry has non-null lastUsedTime and timeoutTime.
     *
     * Stale entries may remain in the map until a subsequent put
     * operation removes them.
     */

    /*
     * Safety from Representation Exposure:
     *
     * All fields are private. The internal map and Entry objects
     * are never returned to clients.
     *
     * Duration, Instant and String are immutable.
     *
     * Stored objects are intentionally returned by get(), as
     * required by the buffer abstraction. Clients must ensure that
     * an object's identifier does not change while it is stored.
     */

    /*
     * Thread Safety Argument:
     *
     * All public operations that access or modify buffer state
     * are synchronized on this FSFTBuffer instance.
     *
     * The private helper methods are called only while the same
     * instance lock is held.
     *
     * Consequently, checking freshness, updating timestamps,
     * removing stale entries, evicting objects and inserting new
     * entries cannot interleave with another buffer operation.
     *
     * The synchronization protects the buffer's internal state,
     * but does not guarantee thread safety of the stored objects.
     */

    /**
     * An internal record containing an object and its timestamps.
     *
     * @param <T> the type of stored object
     */
    private static class Entry<T extends Bufferable> {

        private final T item;
        private Instant lastUsedTime;
        private Instant timeoutTime;

        /**
         * Create an entry whose last-used time is the insertion
         * time and whose timeout time is the insertion time plus
         * the freshness duration.
         *
         * @param item the non-null object to store
         * @param now the insertion time
         * @param timeout the freshness duration
         */
        private Entry(T item, Instant now, Duration timeout) {

            this.item = item;
            this.lastUsedTime = now;
            this.timeoutTime = now.plus(timeout);
        }
    }

    /**
     * Create an empty buffer with a fixed capacity and freshness
     * duration.
     *
     * @param capacity the maximum number of fresh objects;
     *                 must be greater than zero
     * @param timeout the non-null, non-negative freshness duration
     */
    public FSFTBuffer(int capacity, Duration timeout) {

        this.capacity = capacity;
        this.timeout = timeout;
        this.buffer = new HashMap<>();
    }

    /**
     * Add an object to the buffer.
     *
     * <p>Stale objects are removed before insertion.
     *
     * <p>If an object with the same identifier is already present,
     * replace it and reset its last-used time and timeout time.
     *
     * <p>If the buffer is full and the object has a new identifier,
     * evict a least-recently-used fresh object before insertion.
     *
     * <p>When multiple objects have the same last-used time,
     * any one of those objects may be selected for eviction.
     *
     * @param item the non-null object to add, with a non-null
     *             identifier that remains stable while stored
     * @return true if the object is successfully inserted
     *
     * @implNote Worst-case time complexity is O(n), where n is
     *           the number of entries stored in the buffer.
     */
    public synchronized boolean put(B item) {

        Instant now = Instant.now();

        String id = item.id();

        removeStaleItems(now);

        if (!buffer.containsKey(id)
                && buffer.size() >= capacity) {

            removeLRU();
        }

        buffer.put(id, new Entry<>(item, now, timeout));

        return true;
    }

    /**
     * Retrieve a fresh object identified by the given identifier.
     *
     * <p>A successful retrieval updates the object's last-used
     * time but does not change its timeout time.
     *
     * @param id the identifier of the requested object
     * @return the fresh object associated with id
     * @throws NotInBufferException if the object is absent or stale
     *
     * @implNote Expected time complexity is O(1).
     */
    public synchronized B get(String id)
            throws NotInBufferException {

        Instant now = Instant.now();

        Entry<B> entry = buffer.get(id);

        if (entry == null
                || now.isAfter(entry.timeoutTime)) {

            throw new NotInBufferException();
        }

        entry.lastUsedTime = now;

        return entry.item;
    }

    /**
     * Refresh the timeout time of a fresh object.
     *
     * <p>If the object is fresh at time t, its timeout time
     * becomes t plus the freshness duration.
     *
     * <p>This operation does not change the object's last-used
     * time and cannot make a stale object fresh again.
     *
     * @param id the identifier of the object to refresh
     * @return true if the object is successfully refreshed;
     *         false if the object is absent or stale
     *
     * @implNote Expected time complexity is O(1).
     */
    public synchronized boolean touch(String id) {

        Instant now = Instant.now();

        Entry<B> entry = buffer.get(id);

        if (entry == null
                || now.isAfter(entry.timeoutTime)) {

            return false;
        }

        entry.timeoutTime = now.plus(timeout);

        return true;
    }

    /**
     * Remove all entries that are stale at the specified time.
     *
     * <p>Requires the calling thread to hold this buffer's lock.
     *
     * @param now the time at which freshness is evaluated
     */
    private void removeStaleItems(Instant now) {

        buffer.entrySet().removeIf(
                entry -> now.isAfter(
                        entry.getValue().timeoutTime));
    }

    /**
     * Remove an entry with the earliest last-used time.
     *
     * <p>Requires the calling thread to hold this buffer's lock.
     * Stale entries should have been removed before this method
     * is called.
     */
    private void removeLRU() {

        String lruId = null;

        Instant oldestTime = null;

        for (Map.Entry<String, Entry<B>> entry
                : buffer.entrySet()) {

            Instant lastUsedTime =
                    entry.getValue().lastUsedTime;

            if (oldestTime == null
                    || lastUsedTime.isBefore(oldestTime)) {

                oldestTime = lastUsedTime;

                lruId = entry.getKey();
            }
        }

        if (lruId != null) {

            buffer.remove(lruId);
        }
    }
}
