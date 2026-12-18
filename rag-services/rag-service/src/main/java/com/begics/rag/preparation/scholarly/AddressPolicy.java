package com.begics.rag.preparation.scholarly;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;

/** Decides which resolved addresses an outbound import request may connect to. */
@FunctionalInterface
public interface AddressPolicy {
  boolean allows(InetAddress address);

  /** Only public unicast addresses: no loopback, private, link-local, shared, documentation or reserved ranges. */
  static AddressPolicy publicOnly() {
    return AddressPolicy::isPublic;
  }

  static boolean isPublic(InetAddress address) {
    if (address instanceof Inet4Address) {
      return isPublicV4(address.getAddress(), 0);
    }
    if (address instanceof Inet6Address) {
      return isPublicV6(address.getAddress());
    }
    return false;
  }

  private static boolean isPublicV4(byte[] bytes, int offset) {
    int a = bytes[offset] & 0xff;
    int b = bytes[offset + 1] & 0xff;
    int c = bytes[offset + 2] & 0xff;
    return !(a == 0                                   // "this" network
        || a == 10                                    // private
        || a == 100 && b >= 64 && b <= 127            // shared address space (carrier-grade NAT)
        || a == 127                                   // loopback
        || a == 169 && b == 254                       // link-local, including cloud metadata
        || a == 172 && b >= 16 && b <= 31             // private
        || a == 192 && b == 0 && (c == 0 || c == 2)   // protocol assignments, documentation
        || a == 192 && b == 88 && c == 99             // 6to4 relay anycast
        || a == 192 && b == 168                       // private
        || a == 198 && (b == 18 || b == 19)           // benchmarking
        || a == 198 && b == 51 && c == 100            // documentation
        || a == 203 && b == 0 && c == 113             // documentation
        || a >= 224);                                 // multicast, reserved, broadcast
  }

  private static boolean isPublicV6(byte[] bytes) {
    int first = bytes[0] & 0xff;
    int second = bytes[1] & 0xff;
    if (first == 0x00 && second == 0x64 && (bytes[2] & 0xff) == 0xff && (bytes[3] & 0xff) == 0x9b) {
      return isPublicV4(bytes, 12);                   // NAT64 64:ff9b::/96 carries an IPv4 address
    }
    if ((first & 0xe0) != 0x20) {
      return false;                                   // outside global unicast 2000::/3
    }
    if (first == 0x20 && second == 0x01) {
      int third = bytes[2] & 0xff;
      int fourth = bytes[3] & 0xff;
      if (third == 0x00 && fourth == 0x00 || third == 0x0d && fourth == 0xb8) {
        return false;                                 // Teredo 2001::/32, documentation 2001:db8::/32
      }
    }
    if (first == 0x20 && second == 0x02) {
      return isPublicV4(bytes, 2);                    // 6to4 2002::/16 carries an IPv4 address
    }
    return true;
  }
}
