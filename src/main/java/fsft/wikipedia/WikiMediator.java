
package fsft.wikipedia;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import fsft.fsftbuffer.Bufferable;
import fsft.fsftbuffer.FSFTBuffer;
import fsft.fsftbuffer.NotInBufferException;
import fsft.wikipedia.grammar.WikiQueryLexer;
import fsft.wikipedia.grammar.WikiQueryParser;

import io.github.fastily.jwiki.core.Wiki;
import io.github.fastily.jwiki.dwrap.Contrib;

import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.misc.ParseCancellationException;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A thread-safe mediator that provides Wikipedia access,
 * page caching, request statistics and structured queries.
 *
 * <p>Each instance maintains an independent cache and history.
 * The Wikipedia client is shared and initialized lazily.
 */
public class WikiMediator {

    private static final int CACHE_CAPACITY = 100;
    private static final Duration CACHE_TIMEOUT =
            Duration.ofMinutes(5);

    private static final int MAX_INIT_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MS = 1000L;
    private static final Object WIKI_INIT_LOCK = new Object();

    private static Wiki sharedWiki;

    private final FSFTBuffer<WikiPage> cache;
    private final List<Request> history;

    /*
     * Abstraction Function (AF):
     * sharedWiki provides access to English Wikipedia.
     * cache represents previously retrieved page contents,
     * indexed by their requested titles.
     *
     * history represents all recorded requests, including
     * requests restored from persistent storage.
     *
     * Each Request contains a timestamp and an optional term.
     * Non-null terms represent search terms or page titles.
     * Null terms represent statistics or structured queries.
     *
     * Zeitgeist counts non-null terms within a recent window.
     * Peak load considers timestamps of all recorded requests.
     */

    /*
     * Representation Invariant (RI):
     * - cache and history are non-null.
     * - sharedWiki is null or a successfully initialized client.
     * - cache satisfies the FSFTBuffer representation invariant.
     * - Cached page identifiers equal their requested titles.
     * - Cached page titles are non-null.
     * - Every history entry and its timestamp are non-null.
     * - Request terms may be null.
     *
     * Request timestamps need not be distinct or increasing.
     */

    /*
     * Safety from Representation Exposure:
     * The Wiki client, cache and history list are private
     * and are never returned to clients.
     *
     * WikiPage and Request objects are immutable.
     * Statistical and query results use local collections.
     * Search results are not retained by the mediator.
     *
     * History snapshots contain newly created JSON objects.
     * Restoring history reconstructs immutable Request objects.
     */

    /*
     * Thread Safety Argument:
     * All accesses to history are guarded by this instance's
     * intrinsic lock. The cache is protected by FSFTBuffer.
     *
     * All reads and writes of sharedWiki are guarded by
     * WIKI_INIT_LOCK, ensuring safe initialization and publication.
     * Concurrent client usage relies on JWiki's thread safety.
     * The shared client is not reconfigured after initialization.
     *
     * Parsers, temporary maps, sets and lists are local
     * to individual method invocations.
     *
     * Network operations do not hold the history lock.
     * Concurrent cache misses may cause duplicate downloads,
     * but the cache's internal state remains protected.
     */

    /*
     * Complexity:
     * Let n be the number of requests and k be the number
     * of distinct terms within a requested time window.
     *
     * Request recording takes amortized O(1) time.
     * Zeitgeist takes expected O(n + k log k) time
     * and O(k) auxiliary space.
     * Peak load takes O(n log n) worst-case time
     * and O(n) auxiliary space.
     *
     * History storage requires O(n) records.
     * Cache storage is bounded by CACHE_CAPACITY pages,
     * excluding variations in page-content size.
     *
     * Wikipedia operations depend on network latency and
     * data size. Query evaluation additionally depends on
     * the query tree and intermediate result sets.
     *
     * These bounds assume ordinary hash-table performance
     * and exclude individual string-processing costs.
     */

    /**
     * An immutable cached Wikipedia page.
     */
    private static class WikiPage implements Bufferable {

        private final String title;
        private final String text;

        /**
         * Create a cached page.
         *
         * @param title the non-null requested page title
         * @param text the retrieved page content
         */
        private WikiPage(String title, String text) {
            this.title = title;
            this.text = text;
        }

        /**
         * Return the cached page identifier.
         *
         * @return the requested page title
         */
        @Override
        public String id() {
            return title;
        }
    }

    /**
     * An immutable record of a mediator request.
     */
    private static class Request {

        private final Instant time;
        private final String term;

        /**
         * Create a request record.
         *
         * @param time the non-null request timestamp
         * @param term the requested term, or null for a request
         *             that does not contribute to zeitgeist
         */
        private Request(Instant time, String term) {
            this.time = time;
            this.term = term;
        }
    }

    /**
     * Create a mediator with an empty cache and request history.
     * The shared Wikipedia client is initialized when needed.
     */
    public WikiMediator() {
        this.cache = new FSFTBuffer<>(
                CACHE_CAPACITY, CACHE_TIMEOUT);
        this.history = new ArrayList<>();
    }

    /**
     * Return the shared Wikipedia client, initializing it if needed.
     *
     * <p>Retry initialization up to three times when JWiki
     * throws a NullPointerException.
     *
     * @return the initialized Wikipedia client
     * @throws IllegalStateException if initialization repeatedly
     *         fails with a NullPointerException or retry sleep
     *         is interrupted
     */
    private static Wiki getWiki() {

        synchronized (WIKI_INIT_LOCK) {

            if (sharedWiki != null) {
                return sharedWiki;
            }

            for (int attempt = 1;
                 attempt <= MAX_INIT_ATTEMPTS;
                 attempt++) {

                try {
                    sharedWiki = new Wiki.Builder().build();
                    return sharedWiki;

                } catch (NullPointerException e) {

                    if (attempt == MAX_INIT_ATTEMPTS) {
                        throw new IllegalStateException(
                                "Unable to initialize Wikipedia client",
                                e);
                    }

                    try {
                        Thread.sleep(RETRY_DELAY_MS * attempt);

                    } catch (InterruptedException interrupted) {

                        Thread.currentThread().interrupt();

                        throw new IllegalStateException(
                                "Wikipedia initialization interrupted",
                                interrupted);
                    }
                }
            }

            throw new IllegalStateException(
                    "Wikipedia initialization failed");
        }
    }

    /**
     * Search Wikipedia for matching page titles.
     *
     * <p>Records the request for zeitgeist and peak load.
     *
     * @param searchTerm the non-null search term
     * @param limit the maximum number of results
     * @return matching titles, or an empty list if the limit
     *         is non-positive or no results are available
     */
    public List<String> search(String searchTerm, int limit) {

        recordRequest(searchTerm);

        if (limit <= 0) {
            return new ArrayList<>();
        }

        return getWiki().search(searchTerm, limit);
    }

    /**
     * Retrieve Wikipedia page content.
     *
     * <p>Return fresh cached content when available. Otherwise,
     * retrieve the page through JWiki and cache its content.
     * Every invocation is recorded for request statistics.
     *
     * @param pageTitle the non-null requested page title
     * @return the page content obtained from the cache or JWiki
     */
    public String getPage(String pageTitle) {

        recordRequest(pageTitle);

        try {
            return cache.get(pageTitle).text;

        } catch (NotInBufferException e) {

            String text = getWiki().getPageText(pageTitle);

            cache.put(new WikiPage(pageTitle, text));

            return text;
        }
    }

    /**
     * Return the most frequently requested search terms and page
     * titles within the specified recent time window.
     *
     * <p>Identical terms contribute to the same count.
     * Results are ordered by decreasing frequency, with ties
     * resolved using natural string ordering.
     *
     * <p>This invocation contributes to peak load only.
     *
     * @param duration the non-null, non-negative window length
     * @param limit the maximum number of results
     * @return distinct terms in frequency order, or an empty
     *         list if the limit is non-positive
     */
    public synchronized List<String> zeitgeist(
            Duration duration, int limit) {

        recordRequest(null);

        Instant now = Instant.now();
        Instant startTime = now.minus(duration);

        Map<String, Integer> counts = new HashMap<>();

        for (Request request : history) {

            if (request.term != null
                    && !request.time.isBefore(startTime)
                    && !request.time.isAfter(now)) {

                counts.put(
                        request.term,
                        counts.getOrDefault(request.term, 0) + 1);
            }
        }

        List<String> results =
                new ArrayList<>(counts.keySet());

        results.sort((a, b) -> {

            int comparison = Integer.compare(
                    counts.get(b), counts.get(a));

            if (comparison == 0) {
                return a.compareTo(b);
            }

            return comparison;
        });

        int resultSize = Math.min(
                Math.max(limit, 0), results.size());

        return new ArrayList<>(
                results.subList(0, resultSize));
    }

    /**
     * Determine the largest number of requests occurring
     * within any historical window of the given duration.
     *
     * <p>Includes all public request operations, including
     * the current invocation. Both window endpoints are included.
     *
     * @param duration the non-null, non-negative window length
     * @return the maximum number of requests in any such window
     */
    public synchronized int peakLoad(Duration duration) {

        recordRequest(null);

        List<Instant> times = new ArrayList<>();

        for (Request request : history) {
            times.add(request.time);
        }

        times.sort(Instant::compareTo);

        int left = 0;
        int maxLoad = 0;

        for (int right = 0; right < times.size(); right++) {

            while (left < right
                    && Duration.between(
                            times.get(left),
                            times.get(right)).compareTo(duration) > 0) {

                left++;
            }

            int currentLoad = right - left + 1;

            maxLoad = Math.max(maxLoad, currentLoad);
        }

        return maxLoad;
    }

    /**
     * Record a request at the current time.
     *
     * @param term the search term or page title,
     *             or null for requests without a zeitgeist term
     */
    private synchronized void recordRequest(String term) {
        history.add(new Request(Instant.now(), term));
    }

    /**
     * Create an independent JSON snapshot of request history.
     *
     * <p>Null terms are omitted. This operation does not
     * modify history or count as a request.
     *
     * @return a new JSON array containing all request records
     */
    synchronized JsonArray snapshotHistory() {

        JsonArray result = new JsonArray();

        for (Request request : history) {

            JsonObject entry = new JsonObject();

            entry.addProperty(
                    "time", request.time.toString());

            if (request.term != null) {
                entry.addProperty("term", request.term);
            }

            result.add(entry);
        }

        return result;
    }

    /**
     * Replace request history with saved records.
     *
     * <p>Each record must contain a valid ISO-8601 timestamp
     * and an optional string term. Existing history is replaced
     * only after all records have been parsed.
     *
     * @param savedHistory a non-null array of valid saved records
     */
    synchronized void restoreHistory(JsonArray savedHistory) {

        List<Request> restored = new ArrayList<>();

        for (JsonElement element : savedHistory) {

            JsonObject entry = element.getAsJsonObject();

            Instant time = Instant.parse(
                    entry.get("time").getAsString());

            JsonElement termElement = entry.get("term");

            String term =
                    termElement == null || termElement.isJsonNull()
                            ? null
                            : termElement.getAsString();

            restored.add(new Request(time, term));
        }

        history.clear();
        history.addAll(restored);
    }

    /**
     * Execute a structured Wikipedia query.
     *
     * <p>Conditions describe sets of pages. AND represents
     * intersection, while OR represents union.
     * Matching pages are projected into page titles,
     * latest editors or categories.
     *
     * <p>Results contain no duplicates and are sorted by natural
     * string ordering when asc or desc is specified.
     * Queries without conditions return an empty list.
     *
     * <p>Every invocation contributes to peak load,
     * including syntactically invalid queries.
     *
     * @param query the structured query string
     * @return distinct matching results
     * @throws InvalidQueryException if the query is null
     *         or does not satisfy the query grammar
     */
    public List<String> executeQuery(String query)
            throws InvalidQueryException {

        recordRequest(null);

        WikiQueryParser.QueryContext parsedQuery =
                parseQuery(query);

        if (parsedQuery.condition() == null) {
            return new ArrayList<>();
        }

        Set<String> pages =
                evaluateCondition(parsedQuery.condition());

        Set<String> results = new HashSet<>();

        String item = parsedQuery.item().getText();

        switch (item) {

            case "page":

                results.addAll(pages);
                break;

            case "author":

                for (String page : pages) {

                    String author =
                            getWiki().getLastEditor(page);

                    if (author != null && !author.isEmpty()) {
                        results.add(author);
                    }
                }

                break;

            case "category":

                for (String page : pages) {

                    results.addAll(
                            getWiki().getCategoriesOnPage(page));
                }

                break;

            default:

                throw new IllegalStateException(
                        "Unknown query item");
        }

        List<String> resultList =
                new ArrayList<>(results);

        if (parsedQuery.sortOrder() != null) {

            String order =
                    parsedQuery.sortOrder().getText();

            if ("asc".equals(order)) {
                resultList.sort(Comparator.naturalOrder());
            } else {
                resultList.sort(Comparator.reverseOrder());
            }
        }

        return resultList;
    }

    /**
     * Parse and validate a complete structured query.
     *
     * @param query the query string
     * @return the parse tree of a valid query
     * @throws InvalidQueryException if the query is null
     *         or syntactically invalid
     */
    private WikiQueryParser.QueryContext parseQuery(String query)
            throws InvalidQueryException {

        if (query == null) {
            throw new InvalidQueryException("Invalid query");
        }

        WikiQueryLexer lexer =
                new WikiQueryLexer(
                        CharStreams.fromString(query));

        lexer.removeErrorListeners();

        CommonTokenStream tokens =
                new CommonTokenStream(lexer);

        WikiQueryParser parser =
                new WikiQueryParser(tokens);

        parser.removeErrorListeners();
        parser.setErrorHandler(new BailErrorStrategy());

        try {
            return parser.query();

        } catch (ParseCancellationException e) {
            throw new InvalidQueryException("Invalid query");
        }
    }

    /**
     * Recursively evaluate a condition into matching page titles.
     *
     * <p>For AND, evaluate the estimated cheaper condition
     * first and filter its candidates. For OR, combine both
     * result sets.
     *
     * @param condition a non-null, valid condition parse tree
     * @return a mutable set of matching page titles
     */
    private Set<String> evaluateCondition(
            WikiQueryParser.ConditionContext condition) {

        if (condition.simpleCondition() != null) {

            return evaluateSimpleCondition(
                    condition.simpleCondition());
        }

        WikiQueryParser.ConditionContext leftCondition =
                condition.condition(0);

        WikiQueryParser.ConditionContext rightCondition =
                condition.condition(1);

        if (condition.AND() != null) {

            if (conditionCost(leftCondition)
                    > conditionCost(rightCondition)) {

                WikiQueryParser.ConditionContext temp =
                        leftCondition;

                leftCondition = rightCondition;
                rightCondition = temp;
            }

            Set<String> candidates =
                    evaluateCondition(leftCondition);

            final WikiQueryParser.ConditionContext filter =
                    rightCondition;

            candidates.removeIf(
                    page -> !matchesCondition(page, filter));

            return candidates;
        }

        Set<String> left =
                evaluateCondition(leftCondition);

        Set<String> right =
                evaluateCondition(rightCondition);

        left.addAll(right);

        return left;
    }

    /**
     * Evaluate a simple title, category or author condition.
     *
     * @param condition a non-null, valid simple condition
     * @return a mutable set of matching page titles
     */
    private Set<String> evaluateSimpleCondition(
            WikiQueryParser.SimpleConditionContext condition) {

        String value = decodeString(
                condition.STRING().getText());

        Set<String> results = new HashSet<>();

        if (condition.TITLE() != null) {

            if (exactTitleExists(value)) {
                results.add(value);
            }

        } else if (condition.CATEGORY() != null) {

            results.addAll(
                    getWiki().getCategoryMembers(
                            categoryTitle(value)));

        } else if (condition.AUTHOR() != null) {

            results.addAll(getPagesByAuthor(value));
        }

        return results;
    }

    /**
     * Check whether Wikipedia contains a page whose actual title
     * exactly equals the supplied string.
     *
     * <p>Wikipedia may normalize requested titles. Comparing the
     * returned title prevents normalized aliases from being
     * incorrectly accepted as exact matches.
     *
     * @param title the non-null title to check
     * @return true if a page with exactly this title exists
     * @throws IllegalStateException if the lookup fails
     */
    private boolean exactTitleExists(String title) {

        if (title.isBlank()
                || title.indexOf('|') >= 0
                || title.indexOf('\u001F') >= 0) {
            return false;
        }

        try (var response = getWiki().basicGET(
                "query",
                "titles", title,
                "formatversion", "2")) {

            if (response == null || !response.isSuccessful()
                    || response.body() == null) {

                throw new IllegalStateException(
                        "Wikipedia title lookup failed");
            }

            JsonObject root = JsonParser.parseString(
                    response.body().string()).getAsJsonObject();

            return responseContainsExactTitle(root, title);

        } catch (IOException e) {

            throw new IllegalStateException(
                    "Wikipedia title lookup failed", e);
        }
    }


    /**
     * Determine whether a Wikipedia API response contains
     * an existing page with the exact requested title.
     *
     * @param root the parsed Wikipedia API response
     * @param title the requested page title
     * @return true if the exact title exists
     * @throws IllegalStateException if the API reports an error
     */
    static boolean responseContainsExactTitle(
            JsonObject root, String title) {

        if (!root.has("query")) {

            if (root.has("error")) {
                throw new IllegalStateException(
                        "Wikipedia title lookup failed");
            }

            return false;
        }

        JsonObject query = root.getAsJsonObject("query");

        JsonArray pages = query.getAsJsonArray("pages");

        if (pages == null) {
            return false;
        }

        for (JsonElement element : pages) {

            JsonObject page = element.getAsJsonObject();

            if (!page.has("missing")
                    && !page.has("invalid")
                    && page.has("pageid")
                    && page.has("title")
                    && title.equals(
                    page.get("title").getAsString())) {

                return true;
            }
        }

        return false;
    }

    /**
     * Determine whether a candidate page satisfies a condition.
     *
     * <p>Compound conditions use short-circuit evaluation
     * to avoid unnecessary Wikipedia requests.
     *
     * @param page the non-null candidate page title
     * @param condition a non-null, valid condition
     * @return true if the page satisfies the condition
     */
    private boolean matchesCondition(
            String page,
            WikiQueryParser.ConditionContext condition) {

        if (condition.simpleCondition() != null) {

            WikiQueryParser.SimpleConditionContext simple =
                    condition.simpleCondition();

            String value = decodeString(
                    simple.STRING().getText());

            if (simple.TITLE() != null) {
                return page.equals(value);
            }

            if (simple.AUTHOR() != null) {

                return value.equals(
                        getWiki().getLastEditor(page));
            }

            if (simple.CATEGORY() != null) {

                return getWiki().getCategoriesOnPage(page).
                        contains(categoryTitle(value));
            }

            return false;
        }

        if (condition.AND() != null) {

            return matchesCondition(
                    page, condition.condition(0))
                    && matchesCondition(
                    page, condition.condition(1));
        }

        return matchesCondition(
                page, condition.condition(0))
                || matchesCondition(
                page, condition.condition(1));
    }

    /**
     * Estimate the relative evaluation cost of a condition.
     *
     * <p>Title, category and author conditions have increasing
     * estimated costs. AND uses the smaller child cost,
     * while OR uses the larger child cost.
     *
     * @param condition a non-null, valid condition
     * @return a relative cost between zero and two
     */
    private int conditionCost(
            WikiQueryParser.ConditionContext condition) {

        if (condition.simpleCondition() != null) {

            WikiQueryParser.SimpleConditionContext simple =
                    condition.simpleCondition();

            if (simple.TITLE() != null) {
                return 0;
            }

            if (simple.CATEGORY() != null) {
                return 1;
            }

            return 2;
        }

        int left =
                conditionCost(condition.condition(0));

        int right =
                conditionCost(condition.condition(1));

        if (condition.AND() != null) {
            return Math.min(left, right);
        }

        return Math.max(left, right);
    }

    /**
     * Retrieve pages whose most recent editor is the given author.
     *
     * <p>Deduplicate contribution titles before checking their
     * most recent editors.
     *
     * @param author the non-null editor name
     * @return a mutable set of matching page titles
     */
    private Set<String> getPagesByAuthor(String author) {

        Set<String> candidates = new HashSet<>();

        List<Contrib> contributions =
                getWiki().getContribs(
                        author,
                        -1,
                        false,
                        false);

        for (Contrib contribution : contributions) {
            candidates.add(contribution.title);
        }

        Set<String> results = new HashSet<>();

        for (String page : candidates) {

            if (author.equals(getWiki().getLastEditor(page))) {
                results.add(page);
            }
        }

        return results;
    }

    /**
     * Remove surrounding quotes and decode escaped single quotes.
     *
     * @param token a valid STRING token
     * @return the decoded string
     */
    private String decodeString(String token) {

        return token.substring(1, token.length() - 1).
                replace("''", "'");
    }

    /**
     * Convert a category name into a Wikipedia category title.
     *
     * @param category the non-null category name or title
     * @return the category title with its namespace prefix
     */
    private String categoryTitle(String category) {

        if (category.startsWith("Category:")) {
            return category;
        }

        return "Category:" + category;
    }
}
