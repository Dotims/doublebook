package dev.doublebook.edge.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SeatViewTest {

  private static final int SEATS = 12;

  /** News is duplicated and shuffled, and visitors arrive at random moments in between. */
  @ParameterizedTest
  @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
  void everyVisitorEndsWithTheRealMapWhateverOrderNewsArrivesIn(long seed) throws Exception {
    Random random = new Random(seed);
    for (int round = 0; round < 100; round++) {
      char[] real = "F".repeat(SEATS).toCharArray();
      List<SeatView.Seat> news = history(random, real);
      SeatView view = new SeatView(SEATS);
      List<Stream> visitors = new ArrayList<>();
      for (SeatView.Seat change : news) {
        view.apply(change);
        if (random.nextInt(4) == 0) {
          view.tick();
        }
        if (random.nextInt(8) == 0) {
          visitors.add(visitor(view));
        }
      }
      visitors.add(visitor(view));
      view.tick();

      assertThat(view.states()).isEqualTo(new String(real));
      for (Stream visitor : visitors) {
        assertThat(mapSeenBy(visitor)).as("seed %d, round %d", seed, round).isEqualTo(real);
      }
    }
  }

  @Test
  void onlyChangesAreSentAfterTheSnapshot() throws Exception {
    SeatView view = new SeatView(3);
    view.apply(new SeatView.Seat(2, 1, 'H'));
    Stream visitor = visitor(view);
    view.apply(new SeatView.Seat(2, 2, 'S'));
    view.apply(new SeatView.Seat(3, 1, 'H'));
    view.tick();
    view.tick();

    assertThat(textOf(visitor))
        .isEqualTo(
            """
            event: snapshot
            data: {"seats":"FHF"}

            event: seats
            data: {"F":[],"H":[3],"S":[2]}

            """);
  }

  @Test
  void slowVisitorIsSentAwayAndHoldsUpNobody() throws Exception {
    SeatView view = new SeatView(1);
    Stream slow = visitor(view);
    for (int version = 1; version <= 100; version++) {
      view.apply(new SeatView.Seat(1, version, version % 2 == 0 ? 'F' : 'H'));
      view.tick();
    }
    Stream fresh = visitor(view);

    assertThat(textOf(slow)).as("the stream has ended").isEmpty();
    assertThat(textOf(fresh)).startsWith("event: snapshot\ndata: {\"seats\":\"F\"}");
  }

  @Test
  void retiredViewTakesNoVisitors() {
    SeatView view = new SeatView(1);
    assertThat(view.retireAfter(0)).isTrue();

    assertThat(view.open(new Stream())).isFalse();
  }

  @Test
  void watchedViewIsNotRetired() {
    SeatView view = new SeatView(1);
    visitor(view);

    assertThat(view.retireAfter(0)).isFalse();
  }

  /** Seats change up to 5 times each. Returns the changes in the order they arrive. */
  private static List<SeatView.Seat> history(Random random, char[] real) {
    List<SeatView.Seat> news = new ArrayList<>();
    for (int no = 1; no <= SEATS; no++) {
      int changes = random.nextInt(6);
      for (int version = 1; version <= changes; version++) {
        real[no - 1] = "FHS".charAt(random.nextInt(3));
        SeatView.Seat change = new SeatView.Seat(no, version, real[no - 1]);
        news.add(change);
        if (random.nextInt(3) == 0) {
          news.add(change);
        }
      }
    }
    Collections.shuffle(news, random);
    return news;
  }

  private static Stream visitor(SeatView view) {
    Stream stream = new Stream();
    assertThat(view.open(stream)).isTrue();
    return stream;
  }

  /** Everything that waits in the stream. The reader hangs up when nothing is left. */
  private static String textOf(Stream stream) throws InterruptedException {
    ByteArrayOutputStream read = new ByteArrayOutputStream();
    OutputStream reader =
        new OutputStream() {
          @Override
          public void write(int b) {
            throw new UnsupportedOperationException();
          }

          @Override
          public void write(byte[] frame) throws IOException {
            read.write(frame);
            if (stream.isEmpty()) {
              throw new IOException("gone");
            }
          }
        };
    stream.writeTo(reader, Duration.ofSeconds(5));
    return read.toString(StandardCharsets.UTF_8);
  }

  /** What a browser does: takes the snapshot and then follows the changes. */
  private static char[] mapSeenBy(Stream stream) throws InterruptedException {
    char[] seats = {};
    for (String frame : textOf(stream).split("\n\n")) {
      String data = frame.substring(frame.indexOf("data: ") + 6);
      if (frame.startsWith("event: snapshot")) {
        seats = data.replaceAll(".*:\"|\".*", "").toCharArray();
      } else {
        Matcher group = Pattern.compile("\"([FHS])\":\\[([\\d,]*)]").matcher(data);
        while (group.find()) {
          for (String no : group.group(2).split(",")) {
            if (!no.isEmpty()) {
              seats[Integer.parseInt(no) - 1] = group.group(1).charAt(0);
            }
          }
        }
      }
    }
    return seats;
  }
}
