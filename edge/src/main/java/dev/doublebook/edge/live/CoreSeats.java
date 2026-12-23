package dev.doublebook.edge.live;

import dev.doublebook.edge.EdgeProperties;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.OptionalInt;
import java.util.stream.StreamSupport;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the current state of all seats of an event from the core. */
@Component
class CoreSeats {

  private final EdgeProperties properties;
  private final JsonMapper json;
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(2))
          .build();

  CoreSeats(EdgeProperties properties, JsonMapper json) {
    this.properties = properties;
    this.json = json;
  }

  /** Empty if there is no such event. */
  OptionalInt count(long eventId) throws IOException, InterruptedException {
    HttpResponse<byte[]> answer = get("/api/v1/events/" + eventId);
    return answer.statusCode() == 404
        ? OptionalInt.empty()
        : OptionalInt.of(body(answer).path("seats").asInt());
  }

  List<SeatView.Seat> all(long eventId) throws IOException, InterruptedException {
    JsonNode seats = body(get("/api/v1/events/" + eventId + "/seats"));
    return StreamSupport.stream(seats.spliterator(), false).map(CoreSeats::seat).toList();
  }

  private HttpResponse<byte[]> get(String path) throws IOException, InterruptedException {
    return http.send(
        HttpRequest.newBuilder(properties.core().resolve(path))
            .timeout(Duration.ofSeconds(10))
            .build(),
        HttpResponse.BodyHandlers.ofByteArray());
  }

  private JsonNode body(HttpResponse<byte[]> answer) throws IOException {
    if (answer.statusCode() != 200) {
      throw new IOException("The core answered " + answer.statusCode() + " to " + answer.uri());
    }
    return json.readTree(answer.body());
  }

  private static SeatView.Seat seat(JsonNode seat) {
    return new SeatView.Seat(
        seat.path("no").asInt(),
        seat.path("version").asLong(),
        seat.path("status").asString().charAt(0));
  }
}
