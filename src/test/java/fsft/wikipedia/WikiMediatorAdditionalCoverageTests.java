
package fsft.wikipedia;

import io.github.fastily.jwiki.core.NS;
import io.github.fastily.jwiki.core.Wiki;
import io.github.fastily.jwiki.dwrap.Contrib;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class WikiMediatorAdditionalCoverageTests {

    private static final int MAX_INIT_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MS = 1000L;
    private static final int MAX_CONTRIBUTIONS = 10;
    private static final int CONTRIBUTION_QUERY_LIMIT =
            MAX_CONTRIBUTIONS + 1;

    private static Wiki referenceWiki;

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
                    throw e;
                }

                Thread.sleep(RETRY_DELAY_MS * attempt);
            }
        }

        throw new IllegalStateException(
                "Unable to initialize reference client");
    }

    private String quote(String value) {

        return "'" + value.replace("'", "''") + "'";
    }

    @Test
    public void testAuthorWithoutMatchingPages()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        String author = "Cpen221NoSuchEditor83927461";

        List<String> results = mediator.executeQuery(
                "get page where author is " + quote(author));

        assertTrue(results.isEmpty());
    }

    @Test
    public void testAuthorCondition()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        Wiki reference = getReferenceWiki();

        String[] candidatePages = {
            "Lynn Canyon Park",
            "Buntzen Lake",
            "Aplysia californica",
            "Grouse Mountain",
            "Jericho Beach"
        };

        String selectedAuthor = null;
        String selectedPage = null;

        for (String page : candidatePages) {

            String author = reference.getLastEditor(page);

            if (author == null || author.isBlank()) {
                continue;
            }

            List<Contrib> contributions =
                    reference.getContribs(
                            author,
                            CONTRIBUTION_QUERY_LIMIT,
                            false,
                            false,
                            NS.MAIN);

            if (!contributions.isEmpty()
                    && contributions.size() <= MAX_CONTRIBUTIONS) {

                selectedAuthor = author;
                selectedPage = page;
                break;
            }
        }

        assumeTrue(
                selectedAuthor != null,
                "No suitable low-activity editor found");

        List<String> results = mediator.executeQuery(
                "get page where author is "
                        + quote(selectedAuthor) + " asc");

        assertTrue(results.contains(selectedPage));

        assertEquals(
                results.size(),
                new HashSet<>(results).size());

        for (int i = 1; i < results.size(); i++) {

            assertTrue(
                    results.get(i - 1).
                            compareTo(results.get(i)) <= 0);
        }
    }

    @Test
    public void testValidQueryWithoutCondition()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results =
                mediator.executeQuery("get page asc");

        assertNotNull(results);

        assertEquals(
                results.size(),
                new HashSet<>(results).size());

        for (int i = 1; i < results.size(); i++) {

            assertTrue(
                    results.get(i - 1).
                            compareTo(results.get(i)) <= 0);
        }
    }

    @Test
    public void testContradictoryAuthorConditions()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(author is 'Cpen221NoSuchEditor83927461' "
                        + "and author is 'Cpen221NoSuchEditor83927462')");

        assertTrue(results.isEmpty());
    }
}
