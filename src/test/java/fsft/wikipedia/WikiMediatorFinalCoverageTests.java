package fsft.wikipedia;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class WikiMediatorFinalCoverageTests {

    private boolean matchesTitle(String json) {

        JsonObject root = JsonParser.parseString(json).
                getAsJsonObject();

        return WikiMediator.responseContainsExactTitle(
                root, "Canada");
    }

    private boolean matchesPage(String page) {

        return matchesTitle(
                "{\"query\":{\"pages\":[" + page + "]}}");
    }

    @Test
    public void testInvalidTitles() throws Exception {

        WikiMediator mediator = new WikiMediator();

        assertTrue(mediator.executeQuery(
                "get page where title is ''").isEmpty());

        assertTrue(mediator.executeQuery(
                        "get page where title is 'Canada|Japan'").
                isEmpty());

        assertTrue(mediator.executeQuery(
                        "get page where title is 'Canada\u001FJapan'").
                isEmpty());
    }

    @Test
    public void testIncompleteApiResponses() {

        assertFalse(matchesTitle("{}"));

        assertFalse(matchesTitle("{\"query\":{}}"));

        assertFalse(matchesTitle(
                "{\"query\":{\"pages\":[]}}"));

        assertThrows(
                IllegalStateException.class,
                () -> matchesTitle("{\"error\":{}}"));
    }

    @Test
    public void testPageValidation() {

        assertFalse(matchesPage(
                "{\"missing\":true,\"title\":\"Canada\"}"));

        assertFalse(matchesPage(
                "{\"invalid\":true,\"title\":\"Canada\"}"));

        assertFalse(matchesPage(
                "{\"title\":\"Canada\"}"));

        assertFalse(matchesPage(
                "{\"pageid\":123}"));

        assertFalse(matchesPage(
                "{\"pageid\":123,\"title\":\"canada\"}"));

        assertTrue(matchesPage(
                "{\"pageid\":123,\"title\":\"Canada\"}"));
    }

    @Test
    public void testRestoredHistoryWithNullAndFutureTerms() {

        WikiMediator mediator = new WikiMediator();

        Instant now = Instant.now();

        JsonArray history = new JsonArray();

        JsonObject past = new JsonObject();

        past.addProperty(
                "time",
                now.minus(Duration.ofHours(1)).toString());

        past.addProperty("term", "Canada");

        history.add(past);

        JsonObject future = new JsonObject();

        future.addProperty(
                "time",
                now.plus(Duration.ofDays(1)).toString());

        future.addProperty("term", "Japan");

        history.add(future);

        JsonObject nullTerm = new JsonObject();

        nullTerm.addProperty("time", now.toString());

        nullTerm.add("term", null);

        history.add(nullTerm);

        mediator.restoreHistory(history);

        assertEquals(
                List.of("Canada"),
                mediator.zeitgeist(Duration.ofDays(1), 2));
    }
}
