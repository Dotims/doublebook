package dev.doublebook.edge.site;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.edge.EdgeTest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SiteTest extends EdgeTest {

  @ParameterizedTest
  @ValueSource(strings = {"/", "/sale"})
  void everyAddressOfThePageServesItFreshAndLockedDown(String path) throws Exception {
    HttpResponse<String> page = send(request(path).header("Accept", "text/html"));

    assertThat(page.statusCode()).isEqualTo(200);
    assertThat(page.body()).contains("test page");
    assertThat(page.headers().firstValue("Cache-Control")).hasValue("no-cache");
    assertThat(page.headers().firstValue("Content-Security-Policy").orElseThrow())
        .contains("default-src 'none'", "script-src 'self'", "frame-ancestors 'none'")
        .doesNotContain("unsafe");
  }

  @Test
  void hashedFilesAreKeptByTheBrowser() throws Exception {
    HttpResponse<String> script = send(request("/assets/app-1a2b3c.js"));

    assertThat(script.statusCode()).isEqualTo(200);
    assertThat(script.headers().firstValue("Cache-Control").orElseThrow())
        .contains("max-age=31536000", "immutable");
  }

  @Test
  void unknownAddressShowsThePageWithAnHonestStatus() throws Exception {
    HttpResponse<String> page = send(request("/nothing").header("Accept", "text/html"));

    assertThat(page.statusCode()).isEqualTo(404);
    assertThat(page.body()).contains("test page");
    assertThat(send(request("/assets/gone.js")).statusCode()).isEqualTo(404);
  }
}
