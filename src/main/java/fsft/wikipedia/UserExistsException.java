package fsft.wikipedia;

/**
 * A checked exception thrown by {@link WikiMediatorServer#addUser(String)}
 * when the user name has already been added.
 */
public class UserExistsException extends Exception {

    public UserExistsException() {
        super();
    }

    public UserExistsException(String message) {
        super(message);
    }
}
