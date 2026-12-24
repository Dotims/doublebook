package dev.doublebook.edge.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.contract.Contract;
import dev.doublebook.edge.EdgeTest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class DescriptionTest extends EdgeTest {

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping routes;

  @Test
  void visitorCanReadTheDescription() throws Exception {
    HttpResponse<String> answer = send(request("/api/v1/openapi.yaml"));

    Contract.check("GET", "/api/v1/openapi.yaml", answer);
    assertThat(answer.body())
        .isEqualTo(
            Files.readString(
                Path.of(System.getProperty("doublebook.rootDir"), "docs", "openapi.yaml")));
  }

  /** The rest goes to the core and to the auditor, and their tests ask the same question. */
  @Test
  void everyAddressOfTheEdgeIsDescribedAndNothingElseIs() {
    Set<String> served = new TreeSet<>();
    routes
        .getHandlerMethods()
        .keySet()
        .forEach(route -> {
          for (RequestMethod method : route.getMethodsCondition().getMethods()) {
            for (String address : route.getPatternValues()) {
              served.add(method + " " + address.replaceAll(":[^}]+}", "}"));
            }
          }
        });
    Set<String> described = Contract.requests();
    described.removeIf(request -> !request.matches(".*/(attacks|live|openapi).*"));

    assertThat(served)
        .filteredOn(route -> route.contains("/api/") && !route.contains("**"))
        .containsExactlyElementsOf(described);
  }
}
