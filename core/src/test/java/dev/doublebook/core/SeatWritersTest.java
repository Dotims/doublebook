package dev.doublebook.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Seat rows are created in the catalog, change in 4 guarded writers and end in the purge. */
class SeatWritersTest {

  private static final Pattern WRITES_SEAT =
      Pattern.compile(
          "\\b(UPDATE|DELETE\\s+FROM|INSERT\\s+INTO)\\s+seat\\b", Pattern.CASE_INSENSITIVE);

  @Test
  void onlyTheKnownClassesWriteSeatRows() throws IOException {
    Path sources = Path.of(System.getProperty("doublebook.rootDir"), "core/src/main");
    Set<String> writers = new TreeSet<>();
    try (Stream<Path> files = Files.walk(sources)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        if (WRITES_SEAT.matcher(Files.readString(file)).find()) {
          writers.add(file.getFileName().toString());
        }
      }
    }

    assertThat(writers)
        .containsExactly(
            "Catalog.java",
            "EventPurge.java",
            "GuardedSeatClaimer.java",
            "GuardedSeatExtender.java",
            "GuardedSeatSeller.java",
            "SeatFreer.java");
  }
}
