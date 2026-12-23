package dev.doublebook.edge.live;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** One open connection. Frames wait in a short queue, so a slow reader never blocks the others. */
final class Stream {

  private static final byte[] HEARTBEAT = ": still here\n\n".getBytes(StandardCharsets.UTF_8);

  private final BlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(64);
  private volatile boolean ended;

  boolean offer(byte[] frame) {
    return frames.offer(frame);
  }

  /** Wakes the writer, which then sees that the stream is over. */
  void end() {
    ended = true;
    frames.clear();
    frames.offer(HEARTBEAT);
  }

  boolean isEmpty() {
    return frames.isEmpty();
  }

  /** Writes until the reader goes away, which only a failed write can show. */
  void writeTo(OutputStream out, Duration heartbeat) throws InterruptedException {
    try {
      while (!ended) {
        byte[] frame = frames.poll(heartbeat.toMillis(), TimeUnit.MILLISECONDS);
        out.write(frame == null ? HEARTBEAT : frame);
        out.flush();
      }
    } catch (IOException e) {
      // The visitor closed the page.
    }
  }
}
