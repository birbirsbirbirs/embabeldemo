package co.ptm.embabeldemo.web;

import com.embabel.agent.api.annotation.LlmTool;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Local web search and page-fetch tools backed by public HTTP endpoints, so the agents do not
 * depend on an external MCP provider.
 */
@Component
public class LocalWebTools {

  private static final URI BING_SEARCH_URI = URI.create("https://www.bing.com/search");
  private static final String USER_AGENT =
      "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
          + "Chrome/131.0.0.0 Safari/537.36";
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
  private static final int MAX_SEARCH_RESULTS = 10;
  private static final int MAX_FETCH_BYTES = 2 * 1024 * 1024;
  private static final int MAX_FETCH_CHARS = 6_000;

  private static final Pattern SCRIPT_OR_STYLE =
      Pattern.compile("(?is)<(script|style|noscript|svg)\\b[^>]*>.*?</\\1\\s*>");
  private static final Pattern HEADING_OR_BLOCK_END =
      Pattern.compile(
          "(?i)</(p|div|li|tr|h[1-6]|section|article|header|footer|br)\\s*>|<br\\s*/?>");
  private static final Pattern TAG = Pattern.compile("(?s)<[^>]+>");
  private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(x?)([0-9a-fA-F]+);");
  private static final Pattern BLANK_LINES = Pattern.compile("\\n\\s*\\n+");

  private final HttpClient httpClient;
  private final URI bingSearchUri;

  public LocalWebTools() {
    this(BING_SEARCH_URI);
  }

  LocalWebTools(URI bingSearchUri) {
    this.bingSearchUri = bingSearchUri;
    this.httpClient =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
  }

  @LlmTool(
      name = "web_search",
      description =
          "Search the public web for current information. Returns up to 10 results with title, "
              + "URL, and snippet. Use focused keyword queries.")
  public String webSearch(
      @LlmTool.Param(description = "Search query keywords, for example vendor or product name")
          String query) {
    if (query == null || query.isBlank()) {
      throw new IllegalArgumentException("query must not be blank");
    }
    var uri =
        URI.create(
            bingSearchUri
                + "?q="
                + URLEncoder.encode(query.strip(), StandardCharsets.UTF_8)
                + "&format=rss&count="
                + MAX_SEARCH_RESULTS);
    try {
      var request =
          HttpRequest.newBuilder(uri)
              .GET()
              .timeout(REQUEST_TIMEOUT)
              .header("User-Agent", USER_AGENT)
              .header("Accept", "application/rss+xml, application/xml, text/xml")
              .build();
      var response =
          httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        throw new IllegalStateException(
            "Web search failed with HTTP status " + response.statusCode());
      }
      return formatSearchResults(parseRssResults(response.body()));
    } catch (IOException e) {
      throw new IllegalStateException("Web search request failed: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Web search request was interrupted", e);
    }
  }

  @LlmTool(
      name = "web_fetch",
      description =
          "Fetch a specific HTTP or HTTPS page and return its readable text content, with scripts "
              + "and markup removed. Use for vendor pages, product pages, or availability evidence.")
  public String webFetch(
      @LlmTool.Param(description = "Absolute http or https URL to fetch") String url) {
    if (url == null || url.isBlank()) {
      throw new IllegalArgumentException("url must not be blank");
    }
    URI uri;
    try {
      uri = URI.create(url.strip());
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Invalid URL: " + url, e);
    }
    var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!("http".equals(scheme) || "https".equals(scheme)) || uri.getHost() == null) {
      throw new IllegalArgumentException("Only absolute http and https URLs are supported");
    }

    try {
      var request =
          HttpRequest.newBuilder(uri)
              .GET()
              .timeout(REQUEST_TIMEOUT)
              .header("User-Agent", USER_AGENT)
              .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8")
              .build();
      var response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        try (var body = response.body()) {
          // Drain/close the body on error.
        }
        throw new IllegalStateException(
            "Page fetch failed with HTTP status " + response.statusCode());
      }

      byte[] bytes;
      try (InputStream body = response.body()) {
        bytes = body.readNBytes(MAX_FETCH_BYTES);
      }
      var contentType = response.headers().firstValue("Content-Type").orElse("");
      var charset = charsetFromContentType(contentType);
      var bodyText = new String(bytes, charset);
      var text =
          contentType.toLowerCase(Locale.ROOT).contains("html")
              ? extractReadableText(bodyText)
              : bodyText.strip();
      if (text.length() > MAX_FETCH_CHARS) {
        text = text.substring(0, MAX_FETCH_CHARS) + "\n[truncated]";
      }
      return "URL: " + response.uri() + "\n\n" + text;
    } catch (IOException e) {
      throw new IllegalStateException("Page fetch request failed: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Page fetch request was interrupted", e);
    }
  }

  private List<SearchResult> parseRssResults(String xml) {
    try {
      var factory = DocumentBuilderFactory.newInstance();
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      factory.setNamespaceAware(false);
      var builder = factory.newDocumentBuilder();
      var document =
          builder.parse(new java.io.ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
      var items = document.getElementsByTagName("item");
      var results = new ArrayList<SearchResult>();
      for (int i = 0; i < items.getLength() && results.size() < MAX_SEARCH_RESULTS; i++) {
        if (items.item(i) instanceof Element item) {
          var title = childText(item, "title");
          var link = childText(item, "link");
          var description = childText(item, "description");
          if (!title.isBlank() && !link.isBlank()) {
            results.add(new SearchResult(title, link, description));
          }
        }
      }
      return results;
    } catch (Exception e) {
      throw new IllegalStateException("Could not parse web search results: " + e.getMessage(), e);
    }
  }

  private static String childText(Element parent, String tagName) {
    NodeList children = parent.getElementsByTagName(tagName);
    if (children.getLength() == 0) {
      return "";
    }
    var text = children.item(0).getTextContent();
    return text == null ? "" : text.strip();
  }

  private static String formatSearchResults(List<SearchResult> results) {
    if (results.isEmpty()) {
      return "No web search results found.";
    }
    var output = new StringBuilder();
    for (int i = 0; i < results.size(); i++) {
      var result = results.get(i);
      output
          .append(i + 1)
          .append(". ")
          .append(result.title())
          .append('\n')
          .append("URL: ")
          .append(result.link())
          .append('\n');
      if (!result.snippet().isBlank()) {
        output.append(result.snippet()).append('\n');
      }
      output.append('\n');
    }
    return output.toString().strip();
  }

  private static Charset charsetFromContentType(String contentType) {
    for (var part : contentType.split(";")) {
      var trimmed = part.trim();
      if (trimmed.toLowerCase(Locale.ROOT).startsWith("charset=")) {
        var name = trimmed.substring("charset=".length()).replace("\"", "").trim();
        try {
          return Charset.forName(name);
        } catch (RuntimeException ignored) {
          // Fall back to UTF-8 below.
        }
      }
    }
    return StandardCharsets.UTF_8;
  }

  static String extractReadableText(String html) {
    var withoutScripts = SCRIPT_OR_STYLE.matcher(html).replaceAll(" ");
    var withLineBreaks = HEADING_OR_BLOCK_END.matcher(withoutScripts).replaceAll("\n");
    var withoutTags = TAG.matcher(withLineBreaks).replaceAll(" ");
    var decoded = decodeEntities(withoutTags);
    var lines = decoded.split("\\R");
    var result = new StringBuilder();
    for (var line : lines) {
      var normalized = line.replaceAll("[\\t\\x0B\\f\\r ]+", " ").strip();
      if (!normalized.isEmpty()) {
        if (result.length() > 0) {
          result.append('\n');
        }
        result.append(normalized);
      }
    }
    return BLANK_LINES.matcher(result.toString()).replaceAll("\n").strip();
  }

  private static String decodeEntities(String text) {
    var decoded =
        text.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'");
    Matcher matcher = NUMERIC_ENTITY.matcher(decoded);
    var result = new StringBuilder();
    while (matcher.find()) {
      String replacement;
      try {
        int codePoint = Integer.parseInt(matcher.group(2), matcher.group(1).isEmpty() ? 10 : 16);
        replacement = new String(Character.toChars(codePoint));
      } catch (RuntimeException e) {
        replacement = matcher.group();
      }
      matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
    }
    matcher.appendTail(result);
    return result.toString();
  }

  private record SearchResult(String title, String link, String snippet) {}
}
