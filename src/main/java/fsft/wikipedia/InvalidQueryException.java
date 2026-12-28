package fsft.wikipedia;

/**
 * A checked exception for queries that cannot be parsed (Task 5).
 * See the assignment description.
 */
public class InvalidQueryException extends Exception {

    public InvalidQueryException() {
        super();
    }

    public InvalidQueryException(String message) {
        super(message);
    }
}
