package dev.doublebook.contract;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Compares what a program answers with what docs/openapi.yaml says. */
public final class Contract {

  private static final Set<String> METHODS = Set.of("get", "post", "put", "patch", "delete");
  private static final Map<Integer, String> REFUSALS =
      Map.of(404, "NOT_FOUND", 405, "METHOD_NOT_ALLOWED");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode API = read();
  private static final Map<String, Pattern> ADDRESSES =
      API.path("paths")
          .propertyStream()
          .collect(Collectors.toMap(Map.Entry::getKey, e -> pattern(e.getKey(), e.getValue())));
  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(
          Dialects.getOpenApi31(),
          registry ->
              registry.schemaRegistryConfig(
                  SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
  private static final ConcurrentMap<JsonNode, Schema> SCHEMAS = new ConcurrentHashMap<>();

  private Contract() {}

  /** Every request that the description knows, such as "GET /api/v1/holds/{holdId}". */
  public static Set<String> requests() {
    Set<String> requests = new TreeSet<>();
    API.path("paths")
        .forEachEntry((address, methods) ->
            methods.propertyNames().stream()
                .filter(METHODS::contains)
                .map(method -> method.toUpperCase(Locale.ROOT) + " " + address)
                .forEach(requests::add));
    return requests;
  }

  /** What is not in the description has to be refused, so nothing can be added in silence. */
  public static void check(String method, String path, HttpResponse<String> answer) {
    String told = "%s %s got %d %s".formatted(method, path, answer.statusCode(), answer.body());
    JsonNode methods =
        ADDRESSES.entrySet().stream()
            .filter(address -> address.getValue().matcher(path).matches())
            .map(address -> API.path("paths").path(address.getKey()))
            .findFirst()
            .orElse(null);
    JsonNode operation = methods == null ? null : methods.get(method.toLowerCase(Locale.ROOT));
    if (operation == null) {
      refused(told, answer);
      return;
    }
    JsonNode promise =
        resolve(operation.path("responses").path(Integer.toString(answer.statusCode())));
    require(promise.isObject(), told, "this status is not described");
    promise
        .path("headers")
        .forEachEntry((name, header) ->
            require(
                !resolve(header).path("required").asBoolean(false)
                    || answer.headers().firstValue(name).isPresent(),
                told,
                "the header " + name + " is missing"));
    if (promise.path("content").isMissingNode()) {
      require(answer.body().isEmpty(), told, "no body is described");
      return;
    }
    String type = answer.headers().firstValue("Content-Type").orElse("nothing");
    JsonNode content = promise.path("content").path(type);
    require(content.isObject(), told, "the type " + type + " is not described");
    if (type.endsWith("/json") || type.endsWith("+json")) {
      fits(told, content.path("schema"), answer.body());
    }
  }

  /** For the messages of a stream, which a description of a whole answer cannot reach. */
  public static void checkMessage(String schema, String json) {
    fits(schema + " " + json, component(schema), json);
  }

  private static void refused(String told, HttpResponse<String> answer) {
    String code = REFUSALS.get(answer.statusCode());
    require(code != null, told, "the description does not know this request");
    require(
        answer.headers().firstValue("Content-Type").orElse("").equals("application/problem+json"),
        told,
        "this is no problem document");
    fits(told, component("Problem"), answer.body());
    require(JSON.readTree(answer.body()).path("code").asString().equals(code), told, "not " + code);
  }

  private static void fits(String told, JsonNode schema, String body) {
    JsonNode json;
    try {
      json = JSON.readTree(body);
    } catch (JacksonException e) {
      throw new AssertionError(told + ": this is not JSON", e);
    }
    List<Error> errors = SCHEMAS.computeIfAbsent(schema, Contract::compile).validate(json);
    require(errors.isEmpty(), told, errors.toString());
  }

  private static Schema compile(JsonNode schema) {
    ObjectNode root = JSON.createObjectNode();
    // References in the description start at its root, so the schema needs one that looks the same.
    root.set("components", API.path("components"));
    root.putArray("allOf").add(schema);
    return REGISTRY.getSchema(root);
  }

  private static JsonNode component(String schema) {
    JsonNode found = API.path("components").path("schemas").path(schema);
    require(found.isObject(), schema, "this schema is not described");
    return found;
  }

  private static JsonNode resolve(JsonNode node) {
    return node.has("$ref") ? API.at(node.path("$ref").asString().substring(1)) : node;
  }

  private static void require(boolean fine, String told, String otherwise) {
    if (!fine) {
      throw new AssertionError(told + ": " + otherwise);
    }
  }

  private static Pattern pattern(String address, JsonNode methods) {
    String regex = address;
    for (JsonNode each : methods.path("parameters")) {
      JsonNode parameter = resolve(each);
      boolean number = parameter.path("schema").path("type").asString().equals("integer");
      regex =
          regex.replace("{" + parameter.path("name").asString() + "}", number ? "\\d+" : "[^/]+");
    }
    return Pattern.compile(regex.replace(".", "\\."));
  }

  private static JsonNode read() {
    try (InputStream file = Contract.class.getResourceAsStream("/openapi.yaml")) {
      JsonNode api = YAMLMapper.builder().build().readTree(file);
      close(api);
      return api;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A client ignores fields that it does not know. Here such a field means that one is missing. */
  private static void close(JsonNode node) {
    if (node instanceof ObjectNode schema
        && schema.path("type").asString("").equals("object")
        && schema.has("properties")
        && !schema.has("additionalProperties")) {
      schema.put("additionalProperties", false);
    }
    node.forEach(Contract::close);
  }
}
