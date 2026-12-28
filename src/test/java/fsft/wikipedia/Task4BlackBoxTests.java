
package fsft.wikipedia;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import cryptography.AESCipher;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.nio.channels.SocketChannel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.time.Duration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Put your own tests for Task 4 (WikiMediatorServer) in this class.
 *
 * <p><b>Warning: write black-box tests.</b> Your tests will be run against
 * buggy implementations, so a test should fail only when an implementation
 * violates the assignment description. Do not expect any behaviour that the
 * description does not specify: a test that depends on unspecified behaviour
 * is a poor black-box test, and it can fail a correct implementation. If the
 * description is unclear about something, ask on Piazza instead of assuming.
 */
public class Task4BlackBoxTests {

    private static final int CONCURRENCY_LEVEL = 4;
    private static final int EXPIRATION_WAIT_MS = 2400;
    private static final int REFRESH_WAIT_MS = 2300;
    private static final int REFRESH_TIMEOUT_SECONDS = 4;
    private static final int REQUEST_COUNT = 3;
    private static final int SEARCH_LIMIT = 3;
    private static final int CLIENT_COUNT = 4;
    private static final int REQUESTS_PER_CLIENT = 5;
    private static final int FUTURE_TIMEOUT_SECONDS = 30;

    private static final String AES_KEY =
            "The sky above the port was the colour of television, "
                    + "tuned to a dead channel";

    private static final Gson GSON = new Gson();

    private static final Path LOCAL = Path.of("local");

    private static final String HOST = "127.0.0.1";

    private static final int CONNECT_TIMEOUT = 5000;

    private static final int READ_TIMEOUT = 20000;

    private WikiMediatorServer server;

    private int port;

    private Path backupDirectory;

    private boolean isolated;

    // ==================== Setup and Cleanup ====================

    @BeforeEach
    public void setUp() throws IOException {

        backupDirectory = Files.createTempDirectory(
                Path.of("."), ".mp3-test-backup-");

        if (Files.exists(LOCAL)) {
            Files.move(
                    LOCAL,
                    backupDirectory.resolve("local"));
        }

        isolated = true;
    }

    @AfterEach
    public void tearDown() throws IOException {

        try {
            stopServer();

        } finally {

            if (isolated) {

                deleteDirectory(LOCAL);

                Path backup =
                        backupDirectory.resolve("local");

                if (Files.exists(backup)) {
                    Files.move(backup, LOCAL);
                }
            }

            if (backupDirectory != null) {
                Files.deleteIfExists(backupDirectory);
            }
        }
    }

    private void deleteDirectory(Path directory)
            throws IOException {

        if (!Files.exists(directory)) {
            return;
        }

        List<Path> paths;

        try (Stream<Path> stream = Files.walk(directory)) {

            paths = stream.
                    sorted(Comparator.reverseOrder()).
                    toList();
        }

        for (Path path : paths) {
            Files.deleteIfExists(path);
        }
    }

    private int findAvailablePort() throws IOException {

        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private void startServer() throws IOException {

        port = findAvailablePort();

        server = new WikiMediatorServer(port, CONCURRENCY_LEVEL);
    }

    private void startServer(Duration sessionTimeout)
            throws IOException {

        port = findAvailablePort();

        server = new WikiMediatorServer(
                port, CONCURRENCY_LEVEL, sessionTimeout);
    }

    private void stopServer() {

        if (server != null) {
            server.shutdown();
            server = null;
        }
    }

    // ==================== Test Client ====================

    private static class TestClient implements AutoCloseable {

        private final Socket socket;

        private final BufferedReader reader;

        private final BufferedWriter writer;

        private final AESCipher cipher =
                new AESCipher(AES_KEY);

        private TestClient(int port) throws IOException {

            socket = SocketChannel.open(
                    StandardProtocolFamily.INET).socket();

            try {

                socket.connect(
                        new InetSocketAddress(HOST, port),
                        CONNECT_TIMEOUT);

                socket.setSoTimeout(READ_TIMEOUT);

                reader = new BufferedReader(
                        new InputStreamReader(
                                socket.getInputStream(),
                                StandardCharsets.UTF_8));

                writer = new BufferedWriter(
                        new OutputStreamWriter(
                                socket.getOutputStream(),
                                StandardCharsets.UTF_8));

            } catch (IOException | RuntimeException e) {

                try {
                    socket.close();

                } catch (IOException closeException) {
                    e.addSuppressed(closeException);
                }

                throw e;
            }
        }

        private void send(JsonObject request)
                throws IOException {

            String json = GSON.toJson(request);

            writer.write(cipher.encrypt(json));

            writer.write("\n");

            writer.flush();
        }

        private JsonObject receive() throws IOException {

            String encrypted = reader.readLine();

            assertNotNull(
                    encrypted,
                    "Server closed the connection");

            return GSON.fromJson(
                    cipher.decrypt(encrypted),
                    JsonObject.class);
        }

        private JsonObject request(JsonObject request)
                throws IOException {

            send(request);

            return receive();
        }

        @Override
        public void close() throws IOException {

            socket.close();
        }
    }

    // ==================== Request Helpers ====================

    private JsonObject loginRequest(String token) {

        JsonObject request = new JsonObject();

        request.addProperty("type", "initiate_session");

        request.addProperty("access_token", token);

        return request;
    }

    private String login(TestClient client, String token)
            throws IOException {

        JsonObject response =
                client.request(loginRequest(token));

        assertStatus("success", response);

        String key =
                response.get("session_key").getAsString();

        assertFalse(key.isBlank());

        return key;
    }

    private JsonObject operationRequest(
            String key, String id, String type) {

        JsonObject request = new JsonObject();

        request.addProperty("session_key", key);

        request.addProperty("id", id);

        request.addProperty("type", type);

        return request;
    }

    private JsonObject peakRequest(
            String key, String id) {

        JsonObject request =
                operationRequest(key, id, "peakLoad");

        request.addProperty("duration", "86400");

        return request;
    }

    private JsonObject zeitgeistRequest(
            String key, String id, int limit) {

        JsonObject request =
                operationRequest(key, id, "zeitgeist");

        request.addProperty("duration", "86400");

        request.addProperty("limit", String.valueOf(limit));

        return request;
    }

    private JsonObject searchRequest(
            String key, String id, String term, int limit) {

        JsonObject request =
                operationRequest(key, id, "search");

        request.addProperty("searchTerm", term);

        request.addProperty("limit", String.valueOf(limit));

        return request;
    }

    private void assertStatus(
            String expected, JsonObject response) {

        assertEquals(
                expected,
                response.get("status").getAsString());
    }

    private void assertAuthenticationFailure(
            JsonObject response) {

        assertStatus("failure", response);

        assertEquals(
                "Authentication Failure",
                response.get("response").getAsString());
    }

    private void assertSuccessfulResponse(
            JsonObject request, JsonObject response) {

        assertStatus("success", response);

        assertEquals(
                request.get("id"),
                response.get("id"));

        assertEquals(
                request.get("session_key"),
                response.get("session_key"));

        assertTrue(response.has("response"));
    }

    // ==================== User Registration ====================

    @Test
    public void testUserRegistration() throws Exception {

        startServer();

        String first = server.addUser("Henry123");

        String second = server.addUser("Alex123");

        String third = server.addUser("H_enry");

        assertNotNull(first);
        assertNotNull(second);
        assertNotNull(third);

        assertFalse(first.isBlank());
        assertFalse(second.isBlank());
        assertFalse(third.isBlank());

        assertNotEquals(first, second);
        assertNotEquals(first, third);
        assertNotEquals(second, third);

        assertThrows(
                UserExistsException.class,
                () -> server.addUser("Henry123"));
    }

    @Test
    public void testInvalidUserNames() throws Exception {

        startServer();

        String[] invalidNames = {

            "123Henry",
            "Short",
            "Henry 123",
            "Henry_123",
            "Henry1234567890123456789"
        };

        for (String name : invalidNames) {

            assertThrows(
                    IllegalArgumentException.class,
                    () -> server.addUser(name));
        }
    }

    // ==================== Authentication ====================

    @Test
    public void testAuthentication() throws Exception {

        startServer();

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            assertAuthenticationFailure(
                    client.request(
                            loginRequest("invalid-token")));

            assertAuthenticationFailure(
                    client.request(
                            peakRequest("invalid-key", "1")));

            String key = login(client, token);

            JsonObject request = peakRequest(key, "2");

            assertSuccessfulResponse(
                    request,
                    client.request(request));
        }
    }

    @Test
    public void testSessionReuseAndDifferentUsers()
            throws Exception {

        startServer();

        String firstToken = server.addUser("Henry123");

        String secondToken = server.addUser("Alex123");

        try (TestClient first = new TestClient(port);
             TestClient second = new TestClient(port)) {

            String firstKey = login(first, firstToken);

            assertEquals(
                    firstKey,
                    login(second, firstToken));

            String secondKey = login(second, secondToken);

            assertNotEquals(firstKey, secondKey);

            JsonObject request =
                    peakRequest(firstKey, "cross-connection");

            assertSuccessfulResponse(
                    request,
                    second.request(request));
        }
    }

    // ==================== Session Expiration ====================

    @Test
    public void testSessionExpiration() throws Exception {

        startServer(Duration.ofSeconds(2));

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String oldKey = login(client, token);

            Thread.sleep(EXPIRATION_WAIT_MS);

            assertAuthenticationFailure(
                    client.request(
                            peakRequest(oldKey, "expired")));

            String newKey = login(client, token);

            JsonObject request =
                    peakRequest(newKey, "new-session");

            assertSuccessfulResponse(
                    request,
                    client.request(request));
        }
    }

    @Test
    public void testSessionRefreshAcrossConnections()
            throws Exception {

        startServer(Duration.ofSeconds(REFRESH_TIMEOUT_SECONDS));

        String token = server.addUser("Henry123");

        try (TestClient first = new TestClient(port);
             TestClient second = new TestClient(port)) {

            String key = login(first, token);

            Thread.sleep(REFRESH_WAIT_MS);

            JsonObject firstRequest =
                    peakRequest(key, "1");

            assertSuccessfulResponse(
                    firstRequest,
                    second.request(firstRequest));

            Thread.sleep(REFRESH_WAIT_MS);

            JsonObject secondRequest =
                    peakRequest(key, "2");

            assertSuccessfulResponse(
                    secondRequest,
                    first.request(secondRequest));
        }
    }

    // ==================== Multiple Requests ====================

    @Test
    public void testMultipleRequestsOnSameConnection()
            throws Exception {

        startServer();

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            for (int i = 1; i <= REQUEST_COUNT; i++) {

                JsonObject request =
                        peakRequest(key, "request-" + i);

                JsonObject response =
                        client.request(request);

                assertSuccessfulResponse(
                        request,
                        response);

                assertTrue(
                        response.get("response").
                                getAsJsonPrimitive().
                                isString());

                assertEquals(
                        String.valueOf(i),
                        response.get("response").getAsString());
            }
        }
    }

    @Test
    public void testPipelinedRequests() throws Exception {

        startServer();

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            client.send(peakRequest(key, "A"));

            client.send(peakRequest(key, "B"));

            client.send(peakRequest(key, "C"));

            Set<String> ids = new HashSet<>();

            for (int i = 0; i < REQUEST_COUNT; i++) {

                JsonObject response = client.receive();

                assertStatus("success", response);

                assertEquals(
                        key,
                        response.get("session_key").getAsString());

                ids.add(
                        response.get("id").getAsString());
            }

            assertEquals(Set.of("A", "B", "C"), ids);
        }
    }

    // ==================== Wikipedia Operations ====================

    @Test
    public void testWikipediaOperations()
            throws Exception {

        startServer(Duration.ofMinutes(1));

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject search =
                    searchRequest(key, "1", "Canada", SEARCH_LIMIT);

            JsonObject searchResponse =
                    client.request(search);

            assertSuccessfulResponse(
                    search,
                    searchResponse);

            assertTrue(
                    searchResponse.get("response").isJsonArray());

            int size = searchResponse.
                    getAsJsonArray("response").size();

            assertTrue(size > 0 && size <= SEARCH_LIMIT);

            JsonObject page =
                    operationRequest(key, "2", "getPage");

            page.addProperty("pageTitle", "Canada");

            JsonObject pageResponse =
                    client.request(page);

            assertSuccessfulResponse(
                    page,
                    pageResponse);

            assertTrue(
                    pageResponse.get("response").
                            getAsJsonPrimitive().
                            isString());

            assertFalse(
                    pageResponse.get("response").
                            getAsString().isBlank());

            JsonObject stats =
                    zeitgeistRequest(key, "3", 1);

            JsonObject statsResponse =
                    client.request(stats);

            assertSuccessfulResponse(
                    stats,
                    statsResponse);

            assertEquals(
                    1,
                    statsResponse.
                            getAsJsonArray("response").size());

            assertEquals(
                    "Canada",
                    statsResponse.getAsJsonArray("response").
                            get(0).getAsString());
        }
    }

    // ==================== Operation Timeout ====================

    @Test
    public void testSuccessfulOperationWithTimeout()
            throws Exception {

        startServer();

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    peakRequest(key, "1");

            request.addProperty("timeout", "10");

            assertSuccessfulResponse(
                    request,
                    client.request(request));
        }
    }

    // ==================== Concurrent Clients ====================

    @Test
    public void testConcurrentClients() throws Exception {

        startServer(Duration.ofMinutes(1));

        String token = server.addUser("Henry123");

        String key;

        try (TestClient client = new TestClient(port)) {

            key = login(client, token);
        }

        ExecutorService executor =
                Executors.newFixedThreadPool(CLIENT_COUNT);

        List<Future<?>> futures = new ArrayList<>();

        try {

            for (int i = 0; i < CLIENT_COUNT; i++) {

                final int clientId = i;

                futures.add(executor.submit(() -> {

                    try (TestClient client =
                                 new TestClient(port)) {

                        for (int j = 0; j < REQUESTS_PER_CLIENT; j++) {

                            JsonObject request =
                                    peakRequest(
                                            key,
                                            clientId + "-" + j);

                            assertSuccessfulResponse(
                                    request,
                                    client.request(request));
                        }
                    }

                    return null;
                }));
            }

            for (Future<?> future : futures) {

                future.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }

        } finally {

            executor.shutdownNow();
        }

        try (TestClient client = new TestClient(port)) {

            JsonObject request =
                    peakRequest(key, "final");

            JsonObject response =
                    client.request(request);

            assertSuccessfulResponse(request, response);

            assertEquals(
                    "21",
                    response.get("response").getAsString());
        }
    }

    // ==================== Persistence ====================

    @Test
    public void testPersistenceAndRestart()
            throws Exception {

        startServer(Duration.ofMinutes(1));

        String token = server.addUser("Henry123");

        String oldKey;

        try (TestClient client = new TestClient(port)) {

            oldKey = login(client, token);

            JsonObject search =
                    searchRequest(oldKey, "1", "Canada", 1);

            assertSuccessfulResponse(
                    search,
                    client.request(search));

            JsonObject peak =
                    peakRequest(oldKey, "2");

            JsonObject response =
                    client.request(peak);

            assertSuccessfulResponse(peak, response);

            assertEquals(
                    "2",
                    response.get("response").getAsString());
        }

        stopServer();

        // Restart immediately on the same port.
        server = new WikiMediatorServer(port, CONCURRENCY_LEVEL);

        assertThrows(
                UserExistsException.class,
                () -> server.addUser("Henry123"));

        try (TestClient client = new TestClient(port)) {

            assertAuthenticationFailure(
                    client.request(
                            peakRequest(oldKey, "old-session")));

            String newKey = login(client, token);

            JsonObject stats =
                    zeitgeistRequest(newKey, "3", 1);

            JsonObject statsResponse =
                    client.request(stats);

            assertSuccessfulResponse(
                    stats,
                    statsResponse);

            assertEquals(
                    "Canada",
                    statsResponse.getAsJsonArray("response").
                            get(0).getAsString());

            JsonObject peak =
                    peakRequest(newKey, "4");

            JsonObject peakResponse =
                    client.request(peak);

            assertSuccessfulResponse(
                    peak,
                    peakResponse);

            assertEquals(
                    "4",
                    peakResponse.get("response").getAsString());
        }
    }

    @Test
    public void testShutdownReleasesPort()
            throws Exception {

        startServer();

        int originalPort = port;

        stopServer();

        // Restart without adding any artificial delay.
        server = new WikiMediatorServer(originalPort, CONCURRENCY_LEVEL);

        String token = server.addUser("Henry123");

        try (TestClient client =
                     new TestClient(originalPort)) {

            assertNotNull(login(client, token));
        }
    }
}
