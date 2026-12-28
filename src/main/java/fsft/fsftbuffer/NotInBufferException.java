package fsft.fsftbuffer;

/**
 * A checked exception thrown by {@link FSFTBuffer#get(String)}
 * when the requested object is not in the buffer.
 */
public class NotInBufferException extends Exception {

    public NotInBufferException() {
        super();
    }

    public NotInBufferException(String message) {
        super(message);
    }
}
