package dev.doublebook.lab;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** A cable between two programs on this machine, and what can happen to a cable. */
public final class Cable implements AutoCloseable {

  /**
   * One connection.
   *
   * @param near the side that has connected
   */
  private record Link(Socket near, Socket far) {}

  private final ServerSocket server;
  private final Set<Link> links = ConcurrentHashMap.newKeySet();
  private volatile int target;
  private volatile boolean unplugged;
  private volatile boolean clogged;
  private volatile Duration delay = Duration.ZERO;

  public Cable(int target) throws IOException {
    this.target = target;
    server = new ServerSocket(0, 200, InetAddress.getLoopbackAddress());
    Thread.startVirtualThread(this::accept);
  }

  public int port() {
    return server.getLocalPort();
  }

  /** For a program that comes back on another port. */
  public void leadTo(int port) {
    target = port;
  }

  /** Every connection breaks and nobody can connect. */
  public void unplug() {
    unplugged = true;
    links.forEach(this::hangUp);
  }

  /** Nothing gets through until the repair, and nobody is told. */
  public void clog() {
    clogged = true;
  }

  /** Every connection there is stays silent for good, as after a crash of the other machine. */
  public void loseConnections() {
    links.clear();
  }

  public void slowDown(Duration delay) {
    this.delay = delay;
  }

  public void repair() {
    unplugged = false;
    clogged = false;
    delay = Duration.ZERO;
  }

  private void accept() {
    try {
      while (true) {
        Socket near = server.accept();
        Thread.startVirtualThread(() -> connect(near));
      }
    } catch (IOException e) {
      // The test is over.
    }
  }

  private void connect(Socket near) {
    try {
      if (unplugged) {
        near.close();
        return;
      }
      Link link = new Link(near, new Socket(InetAddress.getLoopbackAddress(), target));
      links.add(link);
      Thread.startVirtualThread(() -> carry(link, link.near(), link.far()));
      carry(link, link.far(), link.near());
    } catch (IOException e) {
      close(near);
    }
  }

  private void carry(Link link, Socket from, Socket to) {
    try {
      InputStream in = from.getInputStream();
      OutputStream out = to.getOutputStream();
      byte[] bytes = new byte[8192];
      for (int count = in.read(bytes); count >= 0; count = in.read(bytes)) {
        Thread.sleep(delay);
        while (clogged) {
          Thread.sleep(10);
        }
        if (!links.contains(link)) {
          return;
        }
        out.write(bytes, 0, count);
      }
    } catch (IOException e) {
      // One side is gone. The other one hears about it, unless the connection was lost.
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    if (links.contains(link)) {
      hangUp(link);
    }
  }

  private void hangUp(Link link) {
    links.remove(link);
    close(link.near());
    close(link.far());
  }

  private static void close(Socket socket) {
    try {
      socket.close();
    } catch (IOException e) {
      // It is closed anyway.
    }
  }

  @Override
  public void close() throws IOException {
    server.close();
    unplug();
  }
}
