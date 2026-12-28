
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
import java.io.UncheckedIOException;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.time.Duration;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for implementation-specific edge cases and
 * exceptional situations.
 *
 * These tests are separate from the assignment's
 * black-box tests.
 */
public class ImplementationEdgeCaseTests {

    private static final int CONCURRENCY_LEVEL = 4;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;

    private static final Path LOCAL = Path.of("local");

    private static final String AES_KEY =
            "The sky above the port was the colour of television, "
                    + "tuned to a dead channel";

    private static final Gson GSON = new Gson();

    private WikiMediatorServer server;

    private int port;

    private Path backupDirectory;

    private boolean isolated;

    // ==================== Setup and Cleanup ====================

    @BeforeEach
    public void setUp() throws IOException {

        backupDirectory = Files.createTempDirectory(
                Path.of("."), ".mp3-edge-backup-");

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

    private int findAvailablePort() throws IOException {

        try (ServerSocket socket = new ServerSocket(0)) {

            return socket.getLocalPort();
        }
    }

    private void startServer() throws IOException {

        port = findAvailablePort();

        server = new WikiMediatorServer(
                port, CONCURRENCY_LEVEL, Duration.ofMinutes(1));
    }

    private String quote(String value) {

        return "'" + value.replace("'", "''") + "'";
    }

    // ==================== WikiMediator ====================

    @Test
    public void testZeroSearchLimit() {

        WikiMediator mediator = new WikiMediator();

        List<String> results =
                mediator.search("Canada", 0);

        assertNotNull(results);

        assertTrue(results.isEmpty());
    }

    @Test
    public void testNullStructuredQuery() {

        WikiMediator mediator = new WikiMediator();

        assertThrows(
                InvalidQueryException.class,
                () -> mediator.executeQuery(null));
    }

    @Test
    public void testCategoryWithNamespacePrefix()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> categories =
                mediator.executeQuery(
                        "get category where title is 'Canada'");

        assertFalse(categories.isEmpty());

        String category = categories.get(0);

        if (!category.startsWith("Category:")) {

            category = "Category:" + category;
        }

        String query =
                "get page where "
                        + "(title is 'Canada' and category is "
                        + quote(category) + ")";

        assertEquals(
                List.of("Canada"),
                mediator.executeQuery(query));
    }

    // ==================== Constructor Validation ====================

    @Test
    public void testInvalidConcurrencyLevel()
            throws Exception {

        int availablePort = findAvailablePort();

        assertThrows(
                IllegalArgumentException.class,
                () -> server = new WikiMediatorServer(
                        availablePort, 0));

        assertThrows(
                IllegalArgumentException.class,
                () -> server = new WikiMediatorServer(
                        availablePort, -1));
    }

    @Test
    public void testInvalidSessionTimeout()
            throws Exception {

        int availablePort = findAvailablePort();

        assertThrows(
                IllegalArgumentException.class,
                () -> server = new WikiMediatorServer(
                        availablePort,
                        CONCURRENCY_LEVEL,
                        Duration.ZERO));

        assertThrows(
                IllegalArgumentException.class,
                () -> server = new WikiMediatorServer(
                        availablePort,
                        CONCURRENCY_LEVEL,
                        Duration.ofSeconds(-1)));
    }

    // ==================== User Registration ====================

    @Test
    public void testNullUsername() throws Exception {

        startServer();

        assertThrows(
                IllegalArgumentException.class,
                () -> server.addUser(null));
    }

    // ==================== Server Lifecycle ====================

    @Test
    public void testRepeatedShutdownAndClosedServer()
            throws Exception {

        startServer();

        server.addUser("Henry123");

        assertDoesNotThrow(() -> server.shutdown());

        assertDoesNotThrow(() -> server.shutdown());

        assertThrows(
                IllegalStateException.class,
                () -> server.addUser("Alex123"));
    }

    // ==================== Socket Failure ====================

    @Test
    public void testPortAlreadyInUse()
            throws Exception {

        try (ServerSocket occupied =
                     new ServerSocket(0)) {

            int occupiedPort = occupied.getLocalPort();

            assertThrows(
                    UncheckedIOException.class,
                    () -> server = new WikiMediatorServer(
                            occupiedPort, CONCURRENCY_LEVEL));
        }
    }

    // ==================== Persistence Failures ====================

    @Test
    public void testPersistenceReadFailure()
            throws Exception {

        // A directory cannot be read as a JSON state file.
        Files.createDirectories(
                LOCAL.resolve("server-state.json"));

        int availablePort = findAvailablePort();

        assertThrows(
                UncheckedIOException.class,
                () -> server = new WikiMediatorServer(
                        availablePort, CONCURRENCY_LEVEL));
    }

    @Test
    public void testPersistenceWriteFailure()
            throws Exception {

        startServer();

        server.addUser("Henry123");

        // A regular file cannot be used as a directory.
        Files.writeString(
                LOCAL, "Not a directory");

        assertThrows(
                UncheckedIOException.class,
                () -> server.shutdown());
    }

    // ==================== Unknown Operation ====================

    @Test
    public void testUnknownRequestType()
            throws Exception {

        startServer();

        String token = server.addUser("Henry123");

        try (Socket socket = new Socket()) {

            socket.connect(
                    new InetSocketAddress("127.0.0.1", port),
                    CONNECT_TIMEOUT_MS);

            socket.setSoTimeout(READ_TIMEOUT_MS);

            AESCipher cipher = new AESCipher(AES_KEY);

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(
                            socket.getInputStream(),
                            StandardCharsets.UTF_8));

            BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(
                            socket.getOutputStream(),
                            StandardCharsets.UTF_8));

            JsonObject login = new JsonObject();

            login.addProperty(
                    "type", "initiate_session");

            login.addProperty(
                    "access_token", token);

            JsonObject loginResponse =
                    sendRequest(
                            login, cipher, reader, writer);

            assertEquals(
                    "success",
                    loginResponse.get("status").getAsString());

            String key =
                    loginResponse.get("session_key").
                            getAsString();

            assertUnsupportedOperationFails(key, cipher, reader, writer);

            // The connection remains usable after a failed request.
            JsonObject followUp = new JsonObject();

            followUp.addProperty("type", "peakLoad");

            followUp.addProperty("session_key", key);

            followUp.addProperty("id", "follow-up");

            followUp.addProperty("duration", "60");

            JsonObject followUpResponse =
                    sendRequest(
                            followUp, cipher, reader, writer);

            assertEquals(
                    "success",
                    followUpResponse.get("status").getAsString());
        }
    }


    private void assertUnsupportedOperationFails(
            String key,
            AESCipher cipher,
            BufferedReader reader,
            BufferedWriter writer) throws IOException {

        JsonObject request = new JsonObject();

        request.addProperty(
                "type", "unsupportedOperation");

        request.addProperty(
                "session_key", key);

        request.addProperty(
                "id", "unknown-operation");

        JsonObject response =
                sendRequest(
                        request, cipher, reader, writer);

        assertEquals(
                "failed",
                response.get("status").getAsString());

        assertEquals(
                request.get("id"),
                response.get("id"));

        assertEquals(
                request.get("session_key"),
                response.get("session_key"));

        assertFalse(
                response.get("response").
                        getAsString().isBlank());
    }

    private JsonObject sendRequest(
            JsonObject request,
            AESCipher cipher,
            BufferedReader reader,
            BufferedWriter writer) throws IOException {

        String json = GSON.toJson(request);

        writer.write(cipher.encrypt(json));

        writer.write("\n");

        writer.flush();

        String encryptedResponse = reader.readLine();

        assertNotNull(encryptedResponse);

        return GSON.fromJson(
                cipher.decrypt(encryptedResponse),
                JsonObject.class);
    }
}
