package dev.doublebook.edge.guard;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;

/** Who counts as one visitor. */
public final class Addresses {

  private Addresses() {}

  /** One household gets a whole /64 of IPv6 addresses, so only that part identifies a visitor. */
  public static String of(HttpServletRequest request) {
    String remote = request.getRemoteAddr();
    try {
      InetAddress address = InetAddress.getByName(remote);
      return address instanceof Inet6Address
          ? HexFormat.of().formatHex(address.getAddress(), 0, 8)
          : address.getHostAddress();
    } catch (UnknownHostException e) {
      return remote;
    }
  }
}
