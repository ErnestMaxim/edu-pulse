package ingestdynamic.extract;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Removes page boilerplate (navigation, header, footer, sidebars, cookie banners, forms, scripts) and keeps
 * the main content.
 *
 * <p>Steps, in order:
 * <ol>
 *   <li>remove elements that never carry content: scripts, styles, forms, {@code nav}, {@code aside},
 *       {@code footer}, and elements whose ARIA role marks them as navigation, banner, footer or sidebar;</li>
 *   <li>remove hidden elements ({@code hidden}, {@code aria-hidden}, inline {@code display:none});</li>
 *   <li>remove the page {@code header}; a {@code header} inside {@code main} or {@code article} is kept, it
 *       usually holds the article title;</li>
 *   <li>remove elements whose id or class names them as a cookie or consent banner, menu, breadcrumb,
 *       share bar, newsletter box, popup or advert. An element that contains the main content is never
 *       removed this way, so a {@code body class="has-cookie-banner"} does not empty the page;</li>
 *   <li>keep {@code main} (or {@code role=main}), else the only {@code article}, else {@code body}.</li>
 * </ol>
 */
public final class HtmlCleaner {

    private static final String NEVER_CONTENT = String.join(", ",
            "script", "style", "noscript", "template", "link", "meta", "svg", "canvas", "iframe", "object",
            "embed", "form", "button", "input", "select", "textarea", "dialog", "nav", "aside", "footer",
            "[role=navigation]", "[role=banner]", "[role=contentinfo]", "[role=complementary]", "[role=search]",
            "[role=dialog]", "[role=alertdialog]", "[aria-modal=true]");

    private static final String HIDDEN = "[hidden], [aria-hidden=true], "
            + "[style~=(?i)display\\s*:\\s*none], [style~=(?i)visibility\\s*:\\s*hidden]";

    private static final String MAIN = "main, [role=main], article";

    /** Whole words of an id or class (split on space, '-' and '_') that mark boilerplate. */
    private static final Pattern BOILERPLATE_NAME = Pattern.compile(
            "(?i)(?:^|[\\s_-])(?:cookies?|consent|gdpr|cmp|onetrust|cookiebot|cc-window|cc-banner|banner"
                    + "|breadcrumbs?|skip-link|skip-to-content|nav|navbar|navigation|menu|sidebar|share|social"
                    + "|newsletter|popup|modal|advert|ads)(?:$|[\\s_-])");

    private HtmlCleaner() {
    }

    /** Parses {@code html} and returns its cleaned main content. */
    public static Element mainContent(String html, String baseUri) {
        return mainContent(Jsoup.parse(html, baseUri));
    }

    /** Cleans {@code doc} in place and returns its main content element. */
    public static Element mainContent(Document doc) {
        doc.select(NEVER_CONTENT).remove();
        doc.select(HIDDEN).remove();
        for (Element header : doc.select("header")) {
            if (header.closest(MAIN) == null) {
                header.remove();
            }
        }
        removeByName(doc);
        Element main = doc.selectFirst("main, [role=main]");
        if (main != null) {
            return main;
        }
        Elements articles = doc.select("article");
        if (articles.size() == 1) {
            return articles.first();
        }
        return doc.body();
    }

    private static void removeByName(Document doc) {
        List<Element> doomed = new ArrayList<>();
        for (Element el : doc.body().getAllElements()) {
            if (el == doc.body() || el.is(MAIN) || el.selectFirst(MAIN) != null) {
                continue;
            }
            String names = el.id() + " " + el.className();
            if (!names.isBlank() && BOILERPLATE_NAME.matcher(names).find()) {
                doomed.add(el);
            }
        }
        doomed.forEach(Element::remove);
    }
}
