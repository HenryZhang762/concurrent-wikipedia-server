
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
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class WikiMediatorServerCoverageTests {

    private static final int CONCURRENCY_LEVEL = 4;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int NUMERIC_REQUEST_ID = 42;
    private static final int REFRESH_TIMEOUT_SECONDS = 4;
    private static final int REFRESH_WAIT_MS = 2300;
    private static final int EXPIRATION_WAIT_MS = 2500;

    private static final String AES_KEY =
            "The sky above the port was the colour of television, "
                    + "tuned to a dead channel";

    private static final Gson GSON = new Gson();

    private static final Path LOCAL = Path.of("local");

    private WikiMediatorServer server;
    private int port;
    private Path backupDirectory;
    private boolean isolated;

    @BeforeEach
    public void setUp() throws IOException {

        backupDirectory = Files.createTempDirectory(
                Path.of("."), ".mp3-coverage-backup-");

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

            if (server != null) {
                server.shutdown();
            }

        } finally {

            if (isolated) {

                if (Files.exists(LOCAL)) {

                    List<Path> paths;

                    try (Stream<Path> stream =
                                 Files.walk(LOCAL)) {

                        paths = stream.
                                sorted(Comparator.reverseOrder()).
                                toList();
                    }

                    for (Path path : paths) {
                        Files.deleteIfExists(path);
                    }
                }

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

    private void startServer(Duration sessionTimeout)
            throws IOException {

        try (ServerSocket temporary = new ServerSocket(0)) {

            port = temporary.getLocalPort();
        }

        server = new WikiMediatorServer(
                port, CONCURRENCY_LEVEL, sessionTimeout);
    }

    private static class TestClient
            implements AutoCloseable {

        private final Socket socket;
        private final BufferedReader reader;
        private final BufferedWriter writer;

        private final AESCipher cipher =
                new AESCipher(AES_KEY);

        private TestClient(int port) throws IOException {

            socket = SocketChannel.open(
                    StandardProtocolFamily.INET).socket();

            socket.connect(
                    new InetSocketAddress("127.0.0.1", port),
                    CONNECT_TIMEOUT_MS);

            socket.setSoTimeout(READ_TIMEOUT_MS);

            reader = new BufferedReader(
                    new InputStreamReader(
                            socket.getInputStream(),
                            StandardCharsets.UTF_8));

            writer = new BufferedWriter(
                    new OutputStreamWriter(
                            socket.getOutputStream(),
                            StandardCharsets.UTF_8));
        }

        private JsonObject request(JsonObject request)
                throws IOException {

            writer.write(cipher.encrypt(GSON.toJson(request)));
            writer.write("\n");
            writer.flush();

            String encrypted = reader.readLine();

            assertNotNull(encrypted);

            return GSON.fromJson(
                    cipher.decrypt(encrypted),
                    JsonObject.class);
        }

        @Override
        public void close() throws IOException {

            socket.close();
        }
    }

    private String login(TestClient client, String token)
            throws IOException {

        JsonObject request = new JsonObject();

        request.addProperty("type", "initiate_session");
        request.addProperty("access_token", token);

        JsonObject response = client.request(request);

        assertEquals(
                "success",
                response.get("status").getAsString());

        return response.get("session_key").getAsString();
    }

    private JsonObject operation(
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
                operation(key, id, "peakLoad");

        request.addProperty("duration", "86400");

        return request;
    }

    private void assertIdentifiers(
            JsonObject request,
            JsonObject response) {

        assertEquals(
                request.get("id"),
                response.get("id"));

        assertEquals(
                request.get("session_key"),
                response.get("session_key"));
    }

    private void assertSuccess(
            JsonObject request,
            JsonObject response) {

        assertIdentifiers(request, response);

        assertEquals(
                "success",
                response.get("status").getAsString());

        assertTrue(response.has("response"));
    }

    private void assertAuthenticationFailure(
            JsonObject response) {

        assertEquals(
                "failure",
                response.get("status").getAsString());

        assertEquals(
                "Authentication Failure",
                response.get("response").getAsString());
    }

    // ==================== Structured Query ====================

    @Test
    public void testValidStructuredQuery()
            throws Exception {

        startServer(Duration.ofMinutes(1));

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    operation(key, "query-1", "query");

            request.addProperty(
                    "query",
                    "get page where "
                            + "(title is 'Canada' "
                            + "or title is 'Japan') asc");

            JsonObject response = client.request(request);

            assertSuccess(request, response);

            assertTrue(
                    response.get("response").isJsonArray());

            assertEquals(
                    2,
                    response.getAsJsonArray("response").size());

            assertEquals(
                    "Canada",
                    response.getAsJsonArray("response").
                            get(0).getAsString());

            assertEquals(
                    "Japan",
                    response.getAsJsonArray("response").
                            get(1).getAsString());
        }
    }

    @Test
    public void testInvalidStructuredQuery()
            throws Exception {

        startServer(Duration.ofMinutes(1));

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    operation(key, "invalid-query", "query");

            request.addProperty(
                    "query",
                    "get page where");

            JsonObject response = client.request(request);

            assertIdentifiers(request, response);

            assertEquals(
                    "failed",
                    response.get("status").getAsString());

            assertTrue(
                    response.get("response").
                            getAsJsonPrimitive().isString());

            assertFalse(
                    response.get("response").
                            getAsString().isBlank());

            JsonObject followUp =
                    peakRequest(key, "follow-up");

            assertSuccess(
                    followUp,
                    client.request(followUp));
        }
    }

    @Test
    public void testNumericRequestIdPreserved()
            throws Exception {

        startServer(Duration.ofMinutes(1));

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    peakRequest(key, "placeholder");

            request.addProperty("id", NUMERIC_REQUEST_ID);

            JsonObject response = client.request(request);

            assertSuccess(request, response);

            assertTrue(
                    response.get("id").
                            getAsJsonPrimitive().isNumber());

            assertEquals(
                    NUMERIC_REQUEST_ID,
                    response.get("id").getAsInt());
        }
    }

    // ==================== Session Lifecycle ====================

    @Test
    public void testHandshakeRefreshesSession()
            throws Exception {

        startServer(Duration.ofSeconds(REFRESH_TIMEOUT_SECONDS));

        String token = server.addUser("Henry123");

        try (TestClient first = new TestClient(port);
             TestClient second = new TestClient(port)) {

            String originalKey = login(first, token);

            Thread.sleep(REFRESH_WAIT_MS);

            String refreshedKey = login(second, token);

            assertEquals(originalKey, refreshedKey);

            Thread.sleep(REFRESH_WAIT_MS);

            JsonObject request =
                    peakRequest(originalKey, "refreshed");

            assertSuccess(
                    request,
                    first.request(request));
        }
    }

    @Test
    public void testExpiredSessionRejectedAcrossConnections()
            throws Exception {

        startServer(Duration.ofSeconds(2));

        String token = server.addUser("Henry123");

        try (TestClient first = new TestClient(port);
             TestClient second = new TestClient(port)) {

            String oldKey = login(first, token);

            Thread.sleep(EXPIRATION_WAIT_MS);

            assertAuthenticationFailure(
                    second.request(
                            peakRequest(oldKey, "expired-1")));

            assertAuthenticationFailure(
                    first.request(
                            peakRequest(oldKey, "expired-2")));

            String newKey = login(second, token);

            assertNotEquals(oldKey, newKey);

            assertAuthenticationFailure(
                    first.request(
                            peakRequest(oldKey, "expired-3")));

            JsonObject request =
                    peakRequest(newKey, "new-session");

            assertSuccess(
                    request,
                    first.request(request));
        }
    }

    // ==================== Operation Timeout ====================

    @Test
    public void testShortWikipediaTimeout()
            throws Exception {

        startServer(Duration.ofMinutes(1));

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    operation(key, "short-timeout", "getPage");

            request.addProperty(
                    "pageTitle", "Vancouver Island");

            request.addProperty("timeout", "1");

            JsonObject response = client.request(request);

            assertIdentifiers(request, response);

            String status =
                    response.get("status").getAsString();

            if ("success".equals(status)) {

                assertFalse(
                        response.get("response").
                                getAsString().isBlank());

            } else {

                assertEquals("failed", status);

                assertTrue(
                        response.get("response").
                                getAsJsonPrimitive().isString());

                assertFalse(
                        response.get("response").
                                getAsString().isBlank());
            }

            JsonObject followUp =
                    peakRequest(key, "after-timeout");

            assertSuccess(
                    followUp,
                    client.request(followUp));
        }
    }

    @Test
    public void testInvalidServerPort() {

        assertThrows(
                IllegalArgumentException.class,
                () -> new WikiMediatorServer(
                        -1, CONCURRENCY_LEVEL));
    }

    @Test
    public void testInterruptedShutdown() throws Exception {

        startServer(Duration.ofMinutes(1));

        try {
            Thread.currentThread().interrupt();

            server.shutdown();

            assertTrue(Thread.currentThread().isInterrupted());

        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void testDeterministicOperationTimeout()
            throws Exception {

        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);

        WikiMediator slowMediator = new WikiMediator() {

            @Override
            public String getPage(String title) {

                try {
                    release.await();

                } catch (InterruptedException e) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                }

                return "";
            }
        };

        try (ServerSocket temporary = new ServerSocket(0)) {
            port = temporary.getLocalPort();
        }

        server = new WikiMediatorServer(
                port, CONCURRENCY_LEVEL,
                Duration.ofMinutes(1), slowMediator);

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    operation(key, "timeout-test", "getPage");

            request.addProperty("pageTitle", "Canada");
            request.addProperty("timeout", "1");

            JsonObject response = client.request(request);

            assertIdentifiers(request, response);

            assertEquals(
                    "failed",
                    response.get("status").getAsString());

            assertEquals(
                    "Operation timed out",
                    response.get("response").getAsString());

            assertTrue(interrupted.await(
                    READ_TIMEOUT_MS, TimeUnit.MILLISECONDS));

            JsonObject followUp =
                    peakRequest(key, "after-cancellation");

            assertSuccess(followUp, client.request(followUp));

        } finally {
            release.countDown();
        }
    }

    private void startServerWithMediator(WikiMediator customMediator)
            throws IOException {

        try (ServerSocket temporary = new ServerSocket(0)) {
            port = temporary.getLocalPort();
        }

        server = new WikiMediatorServer(
                port, CONCURRENCY_LEVEL,
                Duration.ofMinutes(1), customMediator);
    }

    @Test
    public void testOperationExceptionWithoutMessage()
            throws Exception {

        WikiMediator failingMediator = new WikiMediator() {

            @Override
            public String getPage(String title) {
                throw new IllegalStateException();
            }
        };

        startServerWithMediator(failingMediator);

        String token = server.addUser("Henry123");

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    operation(key, "failure", "getPage");

            request.addProperty("pageTitle", "Canada");

            JsonObject response = client.request(request);

            assertIdentifiers(request, response);

            assertEquals(
                    "failed",
                    response.get("status").getAsString());

            assertEquals(
                    "Operation failed",
                    response.get("response").getAsString());

            JsonObject followUp =
                    peakRequest(key, "follow-up");

            assertSuccess(followUp, client.request(followUp));
        }
    }

    @Test
    public void testInterruptedShutdownWithActiveRequest()
            throws Exception {

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch workerInterrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        WikiMediator blockingMediator = new WikiMediator() {

            @Override
            public String getPage(String title) {

                started.countDown();

                // Simulate an operation that cannot stop immediately.
                while (release.getCount() > 0) {

                    try {
                        release.await();

                    } catch (InterruptedException e) {
                        workerInterrupted.countDown();
                    }
                }

                if (workerInterrupted.getCount() == 0) {
                    Thread.currentThread().interrupt();
                }

                return "";
            }
        };

        startServerWithMediator(blockingMediator);

        String token = server.addUser("Henry123");

        FutureTask<Boolean> shutdownTask = new FutureTask<>(() -> {
            server.shutdown();
            return Thread.currentThread().isInterrupted();
        });

        Thread shutdownThread = new Thread(shutdownTask);

        try (TestClient client = new TestClient(port)) {

            String key = login(client, token);

            JsonObject request =
                    operation(key, "blocking", "getPage");

            request.addProperty("pageTitle", "Canada");

            client.writer.write(
                    client.cipher.encrypt(GSON.toJson(request)));
            client.writer.newLine();
            client.writer.flush();

            assertTrue(started.await(
                    READ_TIMEOUT_MS, TimeUnit.MILLISECONDS));

            shutdownThread.start();

            assertTrue(workerInterrupted.await(
                    READ_TIMEOUT_MS, TimeUnit.MILLISECONDS));

            shutdownThread.interrupt();

            long deadline = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(READ_TIMEOUT_MS);

            while (shutdownThread.isInterrupted()
                    && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }

            assertFalse(shutdownThread.isInterrupted());

        } finally {
            release.countDown();
        }

        assertTrue(shutdownTask.get(
                READ_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    }
}
