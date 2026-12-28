
package fsft.wikipedia;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import cryptography.AccessToken;
import cryptography.AESCipher;
import cryptography.BlowfishCipher;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * A concurrent server that provides authenticated access to
 * Wikipedia operations through encrypted JSON messages.
 *
 * <p>The server manages user registration, session authentication,
 * request execution, operation timeouts and persistent state.
 */
public class WikiMediatorServer {

    private static final Duration DEFAULT_SESSION_TIMEOUT =
            Duration.ofSeconds(15);

    private static final String AES_KEY =
            "The sky above the port was the colour of television, "
                    + "tuned to a dead channel";

    private static final String USERNAME_REGEX =
            "^[a-zA-Z][a-zA-Z0-9_.][a-zA-Z0-9]{4,15}$";

    private static final Path LOCAL_DIRECTORY =
            Path.of("local");

    private static final Path STATE_FILE =
            LOCAL_DIRECTORY.resolve("server-state.json");

    private final Gson gson = new Gson();

    private final AESCipher cipher = new AESCipher(AES_KEY);

    private final WikiMediator mediator;

    private final Map<String, String> users = new HashMap<>();

    private final Map<String, Session> sessions = new HashMap<>();

    private final Set<String> issuedSessionKeys = new HashSet<>();

    private final Object stateLock = new Object();

    private final Set<Socket> connections =
            ConcurrentHashMap.newKeySet();

    private final Duration sessionTimeout;

    private final ServerSocket serverSocket;

    private final ExecutorService connectionPool;

    private final ExecutorService requestPool;

    private final ScheduledThreadPoolExecutor timeoutPool;

    private final Thread listenerThread;

    private volatile boolean running = true;

    /*
     * Abstraction Function (AF):
     *
     * users represents registered users, mapping usernames to
     * salted hashes of their access tokens.
     *
     * sessions maps each user with a recorded session to its
     * session key and expiration time. A session is live exactly
     * when the current time is before its expiration time.
     *
     * issuedSessionKeys contains all session keys issued during
     * the lifetime of this server instance.
     *
     * connections represents client sockets currently tracked
     * by the server.
     *
     * mediator provides Wikipedia operations and maintains
     * the request history.
     *
     * serverSocket and listenerThread provide the listening
     * service. The executor services manage connections,
     * request execution and timeout cancellation.
     *
     * running indicates whether the server accepts new work.
     *
     * STATE_FILE stores user information and mediator statistics
     * from the most recent successful save.
     */

    /*
     * Representation Invariant (RI):
     *
     * - All final reference fields are non-null after construction.
     * - sessionTimeout is positive.
     * - Every username in users satisfies USERNAME_REGEX.
     * - User access tokens are stored as salted password hashes,
     *   not as plaintext tokens.
     * - Every session belongs to a registered user.
     * - Each user has at most one recorded session.
     * - Session keys are non-null and unique among sessions.
     * - Every session key belongs to issuedSessionKeys.
     * - Every session has a non-null expiration timestamp.
     * - connections contains no null sockets.
     * - mediator satisfies its own representation invariant.
     *
     * Expired sessions may remain in sessions until authentication
     * removes them. Closed sockets may temporarily remain in
     * connections until their handlers finish cleanup.
     *
     * Persistent state is assumed to contain valid saved data.
     */

    /*
     * Safety from Representation Exposure:
     *
     * Mutable maps, sets, sessions, sockets and executor services
     * are private and are never returned to clients.
     *
     * Public methods return immutable strings or no value.
     *
     * Access tokens are returned only when a user is registered.
     * Persistent user records contain salted token hashes.
     *
     * Session keys are transmitted through encrypted responses.
     * JSON request and response objects are created internally.
     *
     * The supplied Duration is immutable.
     */

    /*
     * Thread Safety Argument:
     *
     * After construction, stateLock guards all accesses to users,
     * sessions, issuedSessionKeys and mutable Session fields.
     *
     * Registration, session creation, expiration removal and
     * authentication are atomic with respect to one another.
     *
     * State restoration occurs before the listener starts.
     *
     * The volatile running flag provides visibility of shutdown
     * across the listener, connection handlers and request workers.
     *
     * connections is a concurrent set.
     *
     * requestPool limits concurrent operation execution to the
     * configured concurrency level.
     *
     * WikiMediator provides synchronization for its own state.
     *
     * Each ClientConnection serializes writes through its
     * synchronized send method. Its writer is initialized before
     * requests are submitted to executor services.
     *
     * Gson supports concurrent use. Cipher operations rely on
     * the supplied AESCipher implementation using independent
     * Cipher objects for individual operations.
     *
     * FutureTask coordinates operation completion and cancellation.
     *
     * shutdown is synchronized to serialize shutdown calls.
     * It releases stateLock before waiting for worker termination,
     * avoiding a lock dependency between shutdown and workers.
     *
     * Persistent state is saved after worker termination.
     * Independent servers must not concurrently modify STATE_FILE.
     */

    /*
     * Complexity:
     *
     * Let u be the number of registered users, s the number of
     * recorded sessions, h the request-history size and c the
     * number of tracked connections.
     *
     * Access-token verification requires O(u) password-hash
     * comparisons. Registration has the same expected cost,
     * assuming token collisions are rare.
     *
     * Session authentication requires O(s) time under ordinary
     * hash-table assumptions because expired sessions are removed
     * and remaining sessions are scanned.
     *
     * State serialization and persistent storage require
     * O(u + h) records, excluding individual string lengths.
     *
     * Connection cleanup requires O(c) socket closures, excluding
     * the time required for worker termination.
     *
     * The issued-session-key set grows with the total number
     * of sessions created during the server's lifetime.
     *
     * Pending requests and connections consume additional space.
     *
     * Wikipedia operation complexity depends on the mediator,
     * network latency and the amount of data retrieved.
     */

    /**
     * A session containing an immutable key and mutable
     * expiration time.
     *
     * <p>Mutable session state is guarded by stateLock.
     */
    private static class Session {

        private final String key;
        private Instant expiresAt;

        /**
         * Create a session.
         *
         * @param key the non-null session key
         * @param expiresAt the non-null expiration time
         */
        private Session(String key, Instant expiresAt) {
            this.key = key;
            this.expiresAt = expiresAt;
        }
    }

    /**
     * Start a server with a default session timeout of 15 seconds.
     *
     * @param port the listening port
     * @param concurrencyLevel the positive maximum number
     *                         of concurrently executing requests
     * @throws IllegalArgumentException if concurrencyLevel
     *         is not positive or the port is invalid
     * @throws UncheckedIOException if an I/O error prevents startup
     */
    public WikiMediatorServer(int port, int concurrencyLevel) {
        this(port, concurrencyLevel, DEFAULT_SESSION_TIMEOUT);
    }

    /**
     * Restore persistent state and start accepting connections.
     *
     * <p>The constructor binds the listening socket before
     * returning and starts a separate listener thread.
     *
     * @param port the listening port
     * @param concurrencyLevel the positive maximum number
     *                         of concurrently executing requests
     * @param sessionTimeout the positive, non-null session duration
     * @throws IllegalArgumentException if concurrencyLevel or
     *         sessionTimeout is not positive, or the port is invalid
     * @throws NullPointerException if sessionTimeout is null
     * @throws UncheckedIOException if an I/O error prevents startup
     */
    public WikiMediatorServer(int port, int concurrencyLevel,
                              Duration sessionTimeout) {
        this(port, concurrencyLevel, sessionTimeout,
                new WikiMediator());
    }

    /**
     * Start a server using the supplied mediator.
     *
     * @param port the listening port
     * @param concurrencyLevel the positive concurrency limit
     * @param sessionTimeout the positive session duration
     * @param mediator the non-null Wikipedia mediator
     */
    WikiMediatorServer(int port, int concurrencyLevel,
                       Duration sessionTimeout,
                       WikiMediator mediator) {

        if (concurrencyLevel <= 0) {
            throw new IllegalArgumentException(
                    "Invalid concurrency level");
        }

        this.sessionTimeout =
                Objects.requireNonNull(sessionTimeout);

        if (sessionTimeout.isNegative()
                || sessionTimeout.isZero()) {
            throw new IllegalArgumentException(
                    "Invalid session timeout");
        }

        this.mediator = Objects.requireNonNull(mediator);

        loadState();

        serverSocket = openServerSocket(port);

        connectionPool = Executors.newCachedThreadPool();

        requestPool =
                Executors.newFixedThreadPool(concurrencyLevel);

        timeoutPool = new ScheduledThreadPoolExecutor(1);
        timeoutPool.setRemoveOnCancelPolicy(true);

        listenerThread = new Thread(
                this::acceptConnections, "wiki-server-listener");

        listenerThread.start();
    }

    /**
     * Create and bind a listening socket.
     *
     * <p>If configuration or binding fails, close the socket
     * before propagating the exception.
     *
     * @param port the listening port
     * @return the successfully bound server socket
     * @throws UncheckedIOException if an I/O error occurs
     * @throws IllegalArgumentException if the port is invalid
     */
    private ServerSocket openServerSocket(int port) {

        ServerSocket socket;

        try {
            socket = new ServerSocket();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(port));

            return socket;

        } catch (IOException e) {
            closeQuietly(socket);
            throw new UncheckedIOException(e);

        } catch (RuntimeException e) {
            closeQuietly(socket);
            throw e;
        }
    }

    /**
     * Register a new user and generate a unique access token.
     *
     * <p>Only a salted hash of the token is retained.
     *
     * @param userName the username satisfying USERNAME_REGEX
     * @return the newly generated access token
     * @throws IllegalArgumentException if userName is invalid
     * @throws UserExistsException if the username already exists
     * @throws IllegalStateException if the server is closed
     */
    public String addUser(String userName)
            throws UserExistsException {

        synchronized (stateLock) {

            if (!running) {
                throw new IllegalStateException("Server is closed");
            }

            if (userName == null
                    || !userName.matches(USERNAME_REGEX)) {
                throw new IllegalArgumentException(
                        "Invalid username");
            }

            if (users.containsKey(userName)) {
                throw new UserExistsException(
                        "User already exists");
            }

            String token;

            do {
                token = AccessToken.getAccessToken();

            } while (findUserByToken(token) != null);

            String hashedToken = BlowfishCipher.hashPassword(
                    token, BlowfishCipher.gensalt());

            users.put(userName, hashedToken);

            return token;
        }
    }

    /**
     * Find the registered user associated with an access token.
     *
     * <p>Requires stateLock to be held by the calling thread.
     *
     * @param token the access token to verify
     * @return the associated username, or null if not recognized
     */
    private String findUserByToken(String token) {

        if (token == null) {
            return null;
        }

        for (Map.Entry<String, String> user : users.entrySet()) {

            if (BlowfishCipher.verifyPassword(
                    token, user.getValue())) {
                return user.getKey();
            }
        }

        return null;
    }

    /**
     * Authenticate a user and establish or refresh a session.
     *
     * <p>An existing live session retains its key. Otherwise,
     * a new session with a previously unused key is created.
     *
     * @param accessToken the user's access token
     * @return a successful session response or an
     *         authentication failure response
     */
    private JsonObject initiateSession(String accessToken) {

        synchronized (stateLock) {

            if (!running) {
                return authenticationFailure();
            }

            String userName = findUserByToken(accessToken);

            if (userName == null) {
                return authenticationFailure();
            }

            Instant now = Instant.now();

            removeExpiredSessions(now);

            Session session = sessions.get(userName);

            if (session == null) {

                String sessionKey;

                do {
                    sessionKey = AccessToken.getSessionToken();

                } while (!issuedSessionKeys.add(sessionKey));

                session = new Session(
                        sessionKey, now.plus(sessionTimeout));

                sessions.put(userName, session);

            } else {
                session.expiresAt = now.plus(sessionTimeout);
            }

            JsonObject response = new JsonObject();

            response.addProperty("status", "success");
            response.addProperty("session_key", session.key);

            return response;
        }
    }

    /**
     * Validate a session key and refresh its expiration time
     * if the session is live.
     *
     * @param sessionKey the supplied session key
     * @return true if the server accepts the session key;
     *         false otherwise
     */
    private boolean authenticateSession(String sessionKey) {

        synchronized (stateLock) {

            if (!running) {
                return false;
            }

            Instant now = Instant.now();

            removeExpiredSessions(now);

            for (Session session : sessions.values()) {

                if (session.key.equals(sessionKey)) {

                    session.expiresAt = now.plus(sessionTimeout);

                    return true;
                }
            }

            return false;
        }
    }

    /**
     * Remove sessions whose expiration times have been reached.
     *
     * <p>Requires stateLock to be held by the calling thread.
     *
     * @param now the non-null reference time
     */
    private void removeExpiredSessions(Instant now) {

        sessions.entrySet().removeIf(
                entry -> !now.isBefore(
                        entry.getValue().expiresAt));
    }

    /**
     * Construct an authentication failure response.
     *
     * @return a new JSON authentication failure response
     */
    private JsonObject authenticationFailure() {

        JsonObject response = new JsonObject();

        response.addProperty("status", "failure");

        response.addProperty(
                "response", "Authentication Failure");

        return response;
    }

    /**
     * Accept connections and dispatch their handlers until
     * the server stops running.
     *
     * @throws UncheckedIOException if accepting a connection
     *         fails while the server is running
     */
    private void acceptConnections() {

        while (running) {

            try {
                Socket socket = serverSocket.accept();

                connections.add(socket);

                try {
                    connectionPool.execute(
                            new ClientConnection(socket));

                } catch (RejectedExecutionException e) {

                    connections.remove(socket);
                    closeQuietly(socket);
                }

            } catch (IOException e) {

                if (running) {
                    throw new UncheckedIOException(e);
                }

                break;
            }
        }
    }

    /**
     * Handles incoming encrypted requests on one client socket.
     *
     * <p>Responses may be produced by different worker threads.
     * All writes to the connection are serialized.
     */
    private class ClientConnection implements Runnable {

        private final Socket socket;

        private BufferedWriter writer;

        /**
         * Create a handler for an accepted socket.
         *
         * @param socket the non-null client socket
         */
        private ClientConnection(Socket socket) {
            this.socket = socket;
        }

        /**
         * Read and dispatch encrypted JSON requests until the
         * connection ends or the server shuts down.
         *
         * <p>Closes the socket and removes it from the tracked
         * connections when processing ends.
         */
        @Override
        public void run() {

            try {
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(
                                socket.getInputStream(),
                                StandardCharsets.UTF_8));

                writer = new BufferedWriter(
                        new OutputStreamWriter(
                                socket.getOutputStream(),
                                StandardCharsets.UTF_8));

                String encryptedMessage;

                while (running
                        && (encryptedMessage = reader.readLine())
                        != null) {

                    String message =
                            cipher.decrypt(encryptedMessage);

                    JsonObject request = gson.fromJson(
                            message, JsonObject.class);

                    handleRequest(request, this);
                }

            } catch (IOException | RuntimeException e) {
                // End this connection without stopping the server.

            } finally {
                closeQuietly(socket);
                connections.remove(socket);
            }
        }

        /**
         * Send one encrypted JSON response and flush the stream.
         *
         * <p>Requires the connection's writer to be initialized.
         * Does nothing if the server or socket is closed.
         *
         * @param response the non-null response to send
         */
        private synchronized void send(JsonObject response) {

            if (!running || socket.isClosed()) {
                return;
            }

            try {
                String json = gson.toJson(response);

                String encryptedResponse = cipher.encrypt(json);

                writer.write(encryptedResponse);
                writer.write("\n");
                writer.flush();

            } catch (IOException e) {
                closeQuietly(socket);
            }
        }
    }

    /**
     * Process a session handshake or authenticate and dispatch
     * a Wikipedia operation.
     *
     * <p>The request must follow the assignment's JSON protocol.
     * Authentication failures are returned immediately.
     *
     * @param request the non-null, well-formed request
     * @param connection the associated client connection
     */
    private void handleRequest(JsonObject request,
                               ClientConnection connection) {

        String type = request.get("type").getAsString();

        if ("initiate_session".equals(type)) {

            String accessToken =
                    request.get("access_token").getAsString();

            connection.send(initiateSession(accessToken));

            return;
        }

        String sessionKey =
                request.get("session_key").getAsString();

        if (!authenticateSession(sessionKey)) {

            connection.send(authenticationFailure());

            return;
        }

        try {
            requestPool.execute(
                    () -> executeWithTimeout(request, connection));

        } catch (RejectedExecutionException e) {
            // The server is shutting down.
        }
    }

    /**
     * Execute an authenticated Wikipedia operation.
     *
     * <p>The result is encoded according to the request type.
     * Operation exceptions are converted into failed responses.
     *
     * @param request the authenticated, well-formed JSON request
     * @return a success or failure response containing the
     *         original session key and request identifier
     */
    private JsonObject executeOperation(JsonObject request) {

        String type = request.get("type").getAsString();

        try {

            JsonElement result = switch (type) {

                case "search" -> gson.toJsonTree(
                        mediator.search(
                                request.get("searchTerm").getAsString(),
                                request.get("limit").getAsInt()));

                case "getPage" -> new JsonPrimitive(
                        mediator.getPage(
                                request.get("pageTitle").getAsString()));

                case "zeitgeist" -> gson.toJsonTree(
                        mediator.zeitgeist(
                                Duration.ofSeconds(
                                        request.get("duration").getAsLong()),
                                request.get("limit").getAsInt()));

                case "peakLoad" -> new JsonPrimitive(
                        String.valueOf(mediator.peakLoad(
                                Duration.ofSeconds(
                                        request.get("duration").getAsLong()))));

                case "query" -> gson.toJsonTree(
                        mediator.executeQuery(
                                request.get("query").getAsString()));

                default -> throw new IllegalArgumentException(
                        "Unknown request type");
            };

            JsonObject response = createResponse(request);

            response.addProperty("status", "success");
            response.add("response", result);

            return response;

        } catch (RuntimeException | InvalidQueryException e) {

            String message = e.getMessage();

            return failedResponse(
                    request,
                    message == null ? "Operation failed" : message);
        }
    }

    /**
     * Construct a response containing the request's original
     * session key and identifier.
     *
     * @param request a request containing session_key and id
     * @return a new JSON response with the copied fields
     */
    private JsonObject createResponse(JsonObject request) {

        JsonObject response = new JsonObject();

        response.add("session_key", request.get("session_key"));
        response.add("id", request.get("id"));

        return response;
    }

    /**
     * Construct an unsuccessful operation response.
     *
     * @param request the original authenticated request
     * @param message the error message
     * @return a new JSON response with status failed
     */
    private JsonObject failedResponse(JsonObject request,
                                      String message) {

        JsonObject response = createResponse(request);

        response.addProperty("status", "failed");
        response.addProperty("response", message);

        return response;
    }

    /**
     * Execute an operation and arrange cancellation if its
     * optional timeout expires.
     *
     * <p>The timeout is measured from scheduling the cancellation
     * task immediately before operation execution.
     *
     * <p>Cancellation requests interruption of the executing
     * thread and produces a timeout response. Interruption does
     * not guarantee immediate termination of underlying I/O.
     *
     * @param request the authenticated request
     * @param connection the connection receiving the response
     */
    private void executeWithTimeout(JsonObject request,
                                    ClientConnection connection) {

        FutureTask<JsonObject> task =
                new FutureTask<>(() -> executeOperation(request)) {

                    /**
                     * Schedule the response after completion
                     * or cancellation of this task.
                     */
                    @Override
                    protected void done() {

                        JsonObject response;

                        try {
                            response = get();

                        } catch (CancellationException e) {

                            response = failedResponse(
                                    request, "Operation timed out");

                        } catch (ExecutionException e) {

                            response = failedResponse(
                                    request, "Operation failed");

                        } catch (InterruptedException e) {

                            Thread.currentThread().interrupt();

                            response = failedResponse(
                                    request, "Operation interrupted");
                        }

                        sendAsync(connection, response);
                    }
                };

        ScheduledFuture<?> timeoutTask = null;

        try {

            if (request.has("timeout")) {

                long timeout =
                        request.get("timeout").getAsLong();

                timeoutTask = timeoutPool.schedule(
                        () -> task.cancel(true),
                        timeout,
                        TimeUnit.SECONDS);
            }

            task.run();

        } catch (RejectedExecutionException e) {

            task.cancel(true);

        } finally {

            if (timeoutTask != null) {
                timeoutTask.cancel(false);
            }
        }
    }

    /**
     * Submit a response for asynchronous transmission.
     *
     * <p>If the connection executor is shutting down, the
     * response is discarded.
     *
     * @param connection the destination connection
     * @param response the response to transmit
     */
    private void sendAsync(ClientConnection connection,
                           JsonObject response) {

        try {
            connectionPool.execute(
                    () -> connection.send(response));

        } catch (RejectedExecutionException e) {
            // The server is shutting down.
        }
    }

    /**
     * Restore registered users and mediator statistics from disk.
     *
     * <p>Requires execution during construction, before the
     * listener or worker threads can access server state.
     * The state file, if present, must contain valid saved data.
     *
     * <p>No session information is restored.
     *
     * @throws UncheckedIOException if the state file cannot be read
     */
    private void loadState() {

        if (!Files.exists(STATE_FILE)) {
            return;
        }

        try {

            String json = Files.readString(STATE_FILE);

            JsonObject state = gson.fromJson(
                    json, JsonObject.class);

            JsonObject savedUsers =
                    state.getAsJsonObject("users");

            for (Map.Entry<String, JsonElement> entry
                    : savedUsers.entrySet()) {

                users.put(
                        entry.getKey(),
                        entry.getValue().getAsString());
            }

            mediator.restoreHistory(
                    state.getAsJsonArray("history"));

        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Save registered users and mediator statistics to disk.
     *
     * <p>Requires the server's workers to have terminated.
     * Session keys and plaintext access tokens are not saved.
     *
     * @throws UncheckedIOException if persistent state
     *         cannot be written
     */
    private void saveState() {

        JsonObject state = new JsonObject();

        JsonObject savedUsers = new JsonObject();

        synchronized (stateLock) {
            users.forEach(savedUsers::addProperty);
        }

        state.add("users", savedUsers);

        state.add("history", mediator.snapshotHistory());

        try {

            Files.createDirectories(LOCAL_DIRECTORY);

            Files.writeString(
                    STATE_FILE,
                    gson.toJson(state));

        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Stop accepting connections, invalidate all sessions,
     * close client connections and terminate worker threads.
     *
     * <p>On normal completion, user information and mediator
     * statistics have been saved to disk.
     *
     * <p>Subsequent shutdown calls have no effect.
     * Worker termination depends on outstanding operations
     * responding to interruption or otherwise completing.
     *
     * @throws UncheckedIOException if saving state fails
     */
    public synchronized void shutdown() {

        synchronized (stateLock) {

            if (!running) {
                return;
            }

            running = false;

            sessions.clear();
        }

        closeQuietly(serverSocket);

        joinListener();

        for (Socket socket : connections) {
            closeQuietly(socket);
        }

        connectionPool.shutdownNow();
        requestPool.shutdownNow();
        timeoutPool.shutdownNow();

        awaitTermination(connectionPool);
        awaitTermination(requestPool);
        awaitTermination(timeoutPool);

        connections.clear();

        saveState();
    }

    /**
     * Wait until the listener thread terminates.
     *
     * <p>Requires the listening socket to have been closed.
     * Restores the calling thread's interrupt status if
     * interrupted while waiting.
     */
    private void joinListener() {

        boolean interrupted = false;

        while (listenerThread.isAlive()) {

            try {
                listenerThread.join();

            } catch (InterruptedException e) {
                interrupted = true;
            }
        }

        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Wait until an executor has terminated.
     *
     * <p>Requires shutdown to have been initiated for the executor.
     * Restores the calling thread's interrupt status if interrupted.
     *
     * @param executor the non-null executor to wait for
     */
    private void awaitTermination(ExecutorService executor) {

        boolean interrupted = false;

        while (!executor.isTerminated()) {

            try {
                executor.awaitTermination(
                        1, TimeUnit.SECONDS);

            } catch (InterruptedException e) {
                interrupted = true;
            }
        }

        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Attempt to close a resource without propagating an
     * IOException during cleanup.
     *
     * @param resource the non-null resource to close
     */
    private void closeQuietly(Closeable resource) {

        try {
            resource.close();

        } catch (IOException e) {
            // Ignore I/O failures during resource cleanup.
        }
    }
}
