package dev.doublebook.payments;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every fact about money in the order in which it became true. A fact is in the file before anyone
 * hears about it, so it survives a crash of this process. Nothing is ever changed or removed.
 */
final class Ledger implements AutoCloseable {

  enum Type {
    @JsonProperty("created")
    CREATED,
    @JsonProperty("captured")
    CAPTURED,
    @JsonProperty("failed")
    FAILED,
    @JsonProperty("canceled")
    CANCELED,
    @JsonProperty("refunded")
    REFUNDED
  }

  /**
   * @param amountCents what was asked for, taken or given back, depending on the type
   * @param key the idempotency key of the request that caused this, if there was one
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Entry(
      long seq,
      Instant at,
      Type type,
      String payment,
      String reference,
      long event,
      int amountCents,
      String currency,
      Card card,
      Instant expiresAt,
      String key) {}

  private record Header(String ledger, Instant createdAt) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final Header header;
  private final List<Entry> entries;
  private final OutputStream out;

  private Ledger(Header header, List<Entry> entries, OutputStream out) {
    this.header = header;
    this.entries = entries;
    this.out = out;
  }

  static Ledger open(Path file) throws IOException {
    byte[] bytes = Files.exists(file) ? Files.readAllBytes(file) : new byte[0];
    int end = bytes.length;
    // A crash can leave half a line at the end. Nobody has heard about that fact.
    while (end > 0 && bytes[end - 1] != '\n') {
      end--;
    }
    if (end == 0) {
      Ledger empty =
          new Ledger(
              new Header(UUID.randomUUID().toString(), Instant.now()),
              new ArrayList<>(),
              append(file, 0));
      empty.write(empty.header);
      return empty;
    }
    List<String> lines = new String(bytes, 0, end, StandardCharsets.UTF_8).lines().toList();
    List<Entry> entries = new ArrayList<>();
    for (String line : lines.subList(1, lines.size())) {
      entries.add(JSON.readValue(line, Entry.class));
    }
    return new Ledger(JSON.readValue(lines.getFirst(), Header.class), entries, append(file, end));
  }

  private static OutputStream append(Path file, long length) throws IOException {
    FileChannel channel =
        FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    channel.truncate(length);
    channel.position(length);
    return Channels.newOutputStream(channel);
  }

  synchronized void add(Type type, Payment payment, int amountCents, String key) {
    Entry entry =
        new Entry(
            entries.size() + 1L,
            Instant.now(),
            type,
            payment.id(),
            payment.reference(),
            payment.event(),
            amountCents,
            payment.currency(),
            type == Type.CREATED ? payment.card() : null,
            type == Type.CREATED ? payment.expiresAt() : null,
            key);
    write(entry);
    entries.add(entry);
  }

  /**
   * @param last the number of the newest entry, so a reader notices if this ledger got shorter
   */
  record Page(String ledger, long last, List<Entry> entries) {}

  synchronized Page after(long seq, int limit) {
    int from = Math.clamp(seq, 0, entries.size());
    int to = Math.min(entries.size(), from + limit);
    return new Page(header.ledger(), entries.size(), List.copyOf(entries.subList(from, to)));
  }

  synchronized List<Entry> all() {
    return List.copyOf(entries);
  }

  private void write(Object line) {
    try {
      out.write((JSON.writeValueAsString(line) + "\n").getBytes(StandardCharsets.UTF_8));
    } catch (IOException | JacksonException e) {
      throw new UncheckedIOException(new IOException("The ledger cannot be written", e));
    }
  }

  @Override
  public synchronized void close() throws IOException {
    out.close();
  }
}
