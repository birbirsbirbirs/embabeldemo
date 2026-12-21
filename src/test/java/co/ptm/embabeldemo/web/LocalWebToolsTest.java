package co.ptm.embabeldemo.web;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.embabel.agent.api.tool.Tool;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LocalWebToolsTest {

  private HttpServer server;
  private URI baseUri;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext(
        "/search",
        exchange -> {
          var rss =
              """
              <?xml version="1.0" encoding="utf-8"?>
              <rss version="2.0"><channel>
                <item>
                  <title>Example Product</title>
                  <link>https://example.com/product</link>
                  <description>Buy the example product here.</description>
                </item>
                <item>
                  <title>Second Result</title>
                  <link>https://example.org/second</link>
                  <description>Another snippet.</description>
                </item>
              </channel></rss>
              """;
          var bytes = rss.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/rss+xml; charset=utf-8");
          exchange.sendResponseHeaders(200, bytes.length);
          try (var body = exchange.getResponseBody()) {
            body.write(bytes);
          }
        });
    server.createContext(
        "/page",
        exchange -> {
          var html =
              """
              <html>
                <head><title>Vendor page</title><style>.hidden { display: none; }</style></head>
                <body>
                  <script>alert('not visible');</script>
                  <h1>Widget Pro</h1>
                  <p>Price: $19.99 &amp; ships worldwide.</p>
                </body>
              </html>
              """;
          var bytes = html.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
          exchange.sendResponseHeaders(200, bytes.length);
          try (var body = exchange.getResponseBody()) {
            body.write(bytes);
          }
        });
    server.start();
    baseUri = URI.create("http://localhost:" + server.getAddress().getPort());
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void webSearchParsesRssResults() {
    var tools = new LocalWebTools(baseUri.resolve("/search"));

    var result = tools.webSearch("example product");

    assertTrue(result.contains("Example Product"));
    assertTrue(result.contains("https://example.com/product"));
    assertTrue(result.contains("Buy the example product here."));
    assertTrue(result.contains("Second Result"));
  }

  @Test
  void webFetchExtractsReadableText() {
    var tools = new LocalWebTools(baseUri.resolve("/search"));

    var result = tools.webFetch(baseUri.resolve("/page").toString());

    assertTrue(result.contains("Widget Pro"));
    assertTrue(result.contains("Price: $19.99 & ships worldwide."));
    assertFalse(result.contains("not visible"));
    assertFalse(result.contains("display: none"));
  }

  @Test
  void exposesLlmToolsWithExpectedNamesAndParameters() {
    var tools = Tool.fromInstance(new LocalWebTools());

    var names = tools.stream().map(tool -> tool.getDefinition().getName()).toList();
    assertTrue(names.contains("web_search"));
    assertTrue(names.contains("web_fetch"));

    var search =
        tools.stream()
            .filter(t -> t.getDefinition().getName().equals("web_search"))
            .findFirst()
            .orElseThrow();
    var fetch =
        tools.stream()
            .filter(t -> t.getDefinition().getName().equals("web_fetch"))
            .findFirst()
            .orElseThrow();
    assertTrue(search.getDefinition().getInputSchema().toJsonSchema().contains("\"query\""));
    assertTrue(fetch.getDefinition().getInputSchema().toJsonSchema().contains("\"url\""));
  }
}
