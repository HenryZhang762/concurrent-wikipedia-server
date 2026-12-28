
package fsft.wikipedia;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class WikiMediatorCoverageTests {

    /**
     * Escape a value for use in a structured query.
     */
    private String quote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    @Test
    public void testTitleAndCategory() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> categories = mediator.executeQuery(
                "get category where title is 'Canada' asc");

        assertFalse(categories.isEmpty());

        String category = categories.get(0);

        if (category.startsWith("Category:")) {
            category = category.substring("Category:".length());
        }

        String query =
                "get page where (title is 'Canada' "
                        + "and category is " + quote(category) + ")";

        assertEquals(
                List.of("Canada"),
                mediator.executeQuery(query));
    }

    @Test
    public void testCategoryAndTitleReverseOrder()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> categories = mediator.executeQuery(
                "get category where title is 'Canada' asc");

        assertFalse(categories.isEmpty());

        String category = categories.get(0);

        if (category.startsWith("Category:")) {
            category = category.substring("Category:".length());
        }

        String query =
                "get page where (category is "
                        + quote(category)
                        + " and title is 'Canada')";

        assertEquals(
                List.of("Canada"),
                mediator.executeQuery(query));
    }

    @Test
    public void testNonMatchingCategory() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where (title is 'Canada' "
                        + "and category is "
                        + "'CPEN221 Nonexistent Category 83927461')");

        assertTrue(results.isEmpty());
    }

    @Test
    public void testTitleAndAuthor() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> authors = mediator.executeQuery(
                "get author where title is 'Schindler''s List'");

        assertEquals(1, authors.size());

        String author = authors.get(0);

        String query =
                "get page where (title is 'Schindler''s List' "
                        + "and author is " + quote(author) + ")";

        assertEquals(
                List.of("Schindler's List"),
                mediator.executeQuery(query));
    }

    @Test
    public void testAuthorAndTitleReverseOrder()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> authors = mediator.executeQuery(
                "get author where title is 'Schindler''s List'");

        assertEquals(1, authors.size());

        String query =
                "get page where (author is "
                        + quote(authors.get(0))
                        + " and title is 'Schindler''s List')";

        assertEquals(
                List.of("Schindler's List"),
                mediator.executeQuery(query));
    }

    @Test
    public void testNonMatchingAuthor() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where (title is 'Canada' "
                        + "and author is "
                        + "'CPEN221 Nonexistent Author 83927461')");

        assertTrue(results.isEmpty());
    }

    @Test
    public void testNestedAndTrue() throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and "
                        + "(title is 'Canada' "
                        + "and title is 'Canada'))");

        assertEquals(List.of("Canada"), results);
    }

    @Test
    public void testNestedAndFalseFirst()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and "
                        + "(title is 'Japan' "
                        + "and title is 'Canada'))");

        assertTrue(results.isEmpty());
    }

    @Test
    public void testNestedAndFalseSecond()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and "
                        + "(title is 'Canada' "
                        + "and title is 'Japan'))");

        assertTrue(results.isEmpty());
    }

    @Test
    public void testNestedOrTrueFirst()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and "
                        + "(title is 'Canada' "
                        + "or title is 'Japan'))");

        assertEquals(List.of("Canada"), results);
    }

    @Test
    public void testNestedOrTrueSecond()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and "
                        + "(title is 'Japan' "
                        + "or title is 'Canada'))");

        assertEquals(List.of("Canada"), results);
    }

    @Test
    public void testNestedOrBothFalse()
            throws Exception {

        WikiMediator mediator = new WikiMediator();

        List<String> results = mediator.executeQuery(
                "get page where "
                        + "(title is 'Canada' and "
                        + "(title is 'Japan' "
                        + "or title is 'China'))");

        assertTrue(results.isEmpty());
    }
}
