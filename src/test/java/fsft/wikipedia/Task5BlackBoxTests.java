
package fsft.wikipedia;

import io.github.fastily.jwiki.core.Wiki;
import io.github.fastily.jwiki.core.NS;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Put your own tests for Task 5 in this class.
 *
 * <p><b>Warning: write black-box tests.</b> Your tests will be run against
 * buggy implementations, so a test should fail only when an implementation
 * violates the assignment description. Do not expect any behaviour that the
 * description does not specify: a test that depends on unspecified behaviour
 * is a poor black-box test, and it can fail a correct implementation. If the
 * description is unclear about something, ask on Piazza instead of assuming.
 */
public class Task5BlackBoxTests {

    private static final int MAX_INIT_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MS = 1000L;
    private static final int EXPECTED_REQUEST_COUNT = 3;
    private static final int ZEITGEIST_LIMIT = 10;

    private static Wiki referenceWiki;

    // ==================== Reference Client ====================

    private static synchronized Wiki getReferenceWiki()
            throws InterruptedException {

        if (referenceWiki != null) {

            return referenceWiki;
        }

        for (int attempt = 1; attempt <= MAX_INIT_ATTEMPTS; attempt++) {

            try {

                referenceWiki = new Wiki.Builder().build();

                return referenceWiki;

            } catch (NullPointerException e) {

                if (attempt == MAX_INIT_ATTEMPTS) {

                    throw new IllegalStateException(
                            "Reference Wikipedia client unavailable",
                            e);
                }

                Thread.sleep(RETRY_DELAY_MS * attempt);
            }
        }

        throw new IllegalStateException(
                "Reference client initialization failed");
    }

    // ==================== Simple Queries ====================

    @Test
    public void testSimpleTitleQuery() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where title is 'Canada'");

        assertEquals(List.of("Canada"), results);
    }

    @Test
    public void testNonexistentPage() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where title is "
                        + "'CPEN221 Nonexistent Page 83927461'");

        assertTrue(results.isEmpty());
    }

    // ==================== Union and Intersection ====================

    @Test
    public void testOrCondition() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' or title is 'Japan')");

        assertEquals(2, results.size());

        assertEquals(
                Set.of("Canada", "Japan"),
                new HashSet<>(results));
    }

    @Test
    public void testAndCondition() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and title is 'Japan')");

        assertTrue(results.isEmpty());

        List<String> matching = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and title is 'Canada')");

        assertEquals(List.of("Canada"), matching);
    }

    @Test
    public void testNestedConditions() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "((title is 'Canada' or title is 'Japan') "
                        + "and title is 'Canada')");

        assertEquals(List.of("Canada"), results);
    }

    @Test
    public void testNestedUnionAndIntersection()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "((title is 'Canada' and title is 'Japan') "
                        + "or title is 'China')");

        assertEquals(List.of("China"), results);
    }

    // ==================== Sorting ====================

    @Test
    public void testAscendingOrder() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Japan' or "
                        + "(title is 'China' or title is 'Canada')) asc");

        assertEquals(
                List.of("Canada", "China", "Japan"),
                results);
    }

    @Test
    public void testDescendingOrder() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' or "
                        + "(title is 'Japan' or title is 'China')) desc");

        assertEquals(
                List.of("Japan", "China", "Canada"),
                results);
    }

    // ==================== Duplicate Removal ====================

    @Test
    public void testDuplicateRemoval() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' or "
                        + "(title is 'Canada' or title is 'Japan')) asc");

        assertEquals(
                List.of("Canada", "Japan"),
                results);
    }

    // ==================== String Parsing ====================

    @Test
    public void testEscapedSingleQuote() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where title is 'Schindler''s List'");

        assertEquals(
                List.of("Schindler's List"),
                results);
    }

    // ==================== Category Queries ====================

    @Test
    public void testCategoryProjection() throws Exception {

        WikiMediator mediator = new WikiMediator();

        Wiki reference = getReferenceWiki();

        List<String> expected =
                reference.getCategoriesOnPage("Canada");

        List<String> actual = mediator.executeQuery(
                "get category where title is 'Canada'");

        assertFalse(expected.isEmpty());

        assertEquals(
                actual.size(),
                new HashSet<>(actual).size());

        assertEquals(
                normalizeCategories(expected),
                normalizeCategories(actual));
    }

    @Test
    public void testCategoryCondition() throws Exception {

        WikiMediator mediator = new WikiMediator();

        Wiki reference = getReferenceWiki();

        String category = "Countries in North America";

        List<String> expected =
                reference.getCategoryMembers(
                        "Category:" + category, NS.MAIN);

        List<String> actual = mediator.executeQuery(
                "get page where category is '"
                        + category + "'");

        assertFalse(expected.isEmpty());

        assertEquals(
                actual.size(),
                new HashSet<>(actual).size());

        assertTrue(actual.containsAll(expected));
    }

    private Set<String> normalizeCategories(
            List<String> categories) {

        Set<String> results = new HashSet<>();

        for (String category : categories) {

            if (category.startsWith("Category:")) {

                results.add(
                        category.substring("Category:".length()));

            } else {

                results.add(category);
            }
        }

        return results;
    }

    // ==================== Author Query ====================

    @Test
    public void testAuthorProjection() throws Exception {

        WikiMediator mediator = new WikiMediator();

        Wiki reference = getReferenceWiki();

        String expectedAuthor =
                reference.getLastEditor("Canada");

        List<String> actual = mediator.executeQuery(
                "get author where title is 'Canada'");

        assertNotNull(expectedAuthor);
        assertFalse(expectedAuthor.isBlank());

        assertEquals(
                List.of(expectedAuthor),
                actual);
    }

    // ==================== Invalid Grammar ====================

    @Test
    public void testInvalidQueries() {

        WikiMediator mediator = new WikiMediator();

        String[] invalidQueries = {

            "",

            "get",

            "get robot",

            "get page where",

            "get page where title is Canada",

            "get page where title 'Canada'",

            "get page where title is 'Canada",

            "get page where title is 'Canada' asc desc",

            "get page where title is 'Canada' extra",

            "get page where "
                    + "title is 'Canada' and title is 'Japan'",

            "get page where "
                    + "(title is 'Canada' or title is 'Japan'",

            "get page where "
                    + "(title is 'Canada')",

            "get page where "
                    + "(title is 'Canada' xor title is 'Japan')",

            "get page where "
                    + "language is 'English'"
        };

        for (String query : invalidQueries) {

            assertThrows(
                    InvalidQueryException.class,
                    () -> mediator.executeQuery(query),
                    "Expected invalid query: " + query);
        }
    }

    // ==================== Request History ====================

    @Test
    public void testQueryCountsTowardsPeakLoad()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        mediator.executeQuery(
                "get page where title is 'Canada'");

        mediator.executeQuery(
                "get page where title is 'Japan'");

        assertEquals(
                EXPECTED_REQUEST_COUNT,
                mediator.peakLoad(Duration.ofDays(1)));
    }

    @Test
    public void testQueryDoesNotAffectZeitgeist()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        mediator.executeQuery(
                "get page where title is 'Canada'");

        mediator.executeQuery(
                "get page where title is 'Japan'");

        assertTrue(
                mediator.zeitgeist(
                        Duration.ofDays(1), ZEITGEIST_LIMIT).isEmpty());
    }
}
