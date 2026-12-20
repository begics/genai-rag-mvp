package com.begics.rag.preparation.scholarly;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.support.ClassicRequestBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * GETs a URL that came from outside (a configured source or a link returned by one) without letting it reach the
 * private network. Every address a host resolves to must pass the {@link AddressPolicy}, and the connection uses
 * exactly the addresses that were checked. Redirects are followed by hand so each hop is checked again; no proxy,
 * cookies, credentials or retries are used. The body is capped in bytes and in total time.
 */
public class SafeHttpFetcher implements Closeable {
  static final int MAX_REDIRECTS = 3;

  private final AddressPolicy policy;
  private final boolean httpsOnly;
  private final Duration totalTimeout;
  private final CloseableHttpClient client;

  public SafeHttpFetcher(AddressPolicy policy, boolean httpsOnly, Duration connectTimeout, Duration readTimeout,
      Duration totalTimeout, String userAgent) {
    this.policy = policy;
    this.httpsOnly = httpsOnly;
    this.totalTimeout = totalTimeout;
    var connections = PoolingHttpClientConnectionManagerBuilder.create()
        .setDnsResolver(new CheckedResolver(policy))
        .setDefaultConnectionConfig(ConnectionConfig.custom()
            .setConnectTimeout(Timeout.of(connectTimeout))
            .setSocketTimeout(Timeout.of(readTimeout))
            .build())
        .setMaxConnTotal(8)
        .setMaxConnPerRoute(4)
        .build();
    this.client = HttpClients.custom()
        .setConnectionManager(connections)
        .disableRedirectHandling()
        .disableAutomaticRetries()
        .disableCookieManagement()
        .disableAuthCaching()
        .setUserAgent(userAgent)
        .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.of(readTimeout)).build())
        .build();
  }

  /**
   * Writes the body of a 200 response to {@code body} and returns the response; any other status is returned
   * without a body. A body larger than {@code maxBytes} fails with 413.
   */
  public Fetched get(URI uri, String accept, long maxBytes, OutputStream body) {
    return get(uri, accept, Map.of(), maxBytes, body);
  }

  /**
   * As {@link #get(URI, String, long, OutputStream)} with extra request headers, such as an API key. They are sent
   * only to the host that was asked: a redirect to another host never receives them.
   */
  public Fetched get(URI uri, String accept, Map<String, String> headers, long maxBytes, OutputStream body) {
    long deadline = System.nanoTime() + totalTimeout.toNanos();
    URI current = uri;
    for (int hop = 0; ; hop++) {
      check(current);
      Map<String, String> sent = current.getHost().equalsIgnoreCase(uri.getHost()) ? headers : Map.of();
      Hop result = execute(current, accept, sent, maxBytes, body, deadline);
      if (result.redirect() == null) {
        return new Fetched(result.status(), result.contentType(), current);
      }
      if (hop == MAX_REDIRECTS) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The source redirected too many times");
      }
      current = result.redirect();
    }
  }

  /** Rejects a URL before any connection: scheme, port, credentials, and literal addresses. */
  void check(URI uri) {
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    boolean schemeAllowed = httpsOnly ? scheme.equals("https") : scheme.equals("https") || scheme.equals("http");
    if (!schemeAllowed || uri.getHost() == null || uri.getRawUserInfo() != null
        || httpsOnly && uri.getPort() != -1 && uri.getPort() != 443) {
      throw blocked();
    }
    String host = uri.getHost();
    if (host.startsWith("[") || host.chars().allMatch(ch -> Character.isDigit(ch) || ch == '.')) {
      try {
        if (!policy.allows(InetAddress.ofLiteral(host.replace("[", "").replace("]", "")))) {
          throw blocked();
        }
      } catch (IllegalArgumentException malformed) {
        throw blocked();
      }
    }
  }

  private Hop execute(URI uri, String accept, Map<String, String> headers, long maxBytes, OutputStream body,
      long deadline) {
    var builder = ClassicRequestBuilder.get(uri).addHeader("Accept", accept);
    headers.forEach(builder::addHeader);
    var request = builder.build();
    try {
      return client.execute(request, response -> read(uri, response, maxBytes, body, deadline));
    } catch (BlockedAddressException blocked) {
      throw blocked();
    } catch (ResponseStatusException failure) {
      throw failure;
    } catch (InterruptedIOException timeout) {
      throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "The source did not answer in time", timeout);
    } catch (IOException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The source could not be reached", failure);
    }
  }

  private Hop read(URI uri, ClassicHttpResponse response, long maxBytes, OutputStream body, long deadline)
      throws IOException {
    int status = response.getCode();
    HttpEntity entity = response.getEntity();
    String contentType = entity == null ? null : entity.getContentType();
    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
      Header location = response.getFirstHeader("Location");
      if (location == null) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The source sent a redirect without a target");
      }
      try {
        return new Hop(status, contentType, uri.resolve(location.getValue().trim()));
      } catch (IllegalArgumentException malformed) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The source sent an invalid redirect");
      }
    }
    if (status != 200 || entity == null) {
      return new Hop(status, contentType, null);
    }
    if (entity.getContentLength() > maxBytes) {
      throw tooLarge(maxBytes);
    }
    long total = 0;
    byte[] buffer = new byte[16_384];
    try (InputStream input = entity.getContent()) {
      int read;
      while ((read = input.read(buffer)) != -1) {
        total += read;
        if (total > maxBytes) {
          throw tooLarge(maxBytes);
        }
        if (System.nanoTime() > deadline) {
          throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "The download took too long");
        }
        body.write(buffer, 0, read);
      }
    }
    return new Hop(status, contentType, null);
  }

  private static ResponseStatusException tooLarge(long maxBytes) {
    return new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
        "The paper is larger than the " + maxBytes + " byte upload limit");
  }

  private static ResponseStatusException blocked() {
    return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
        "The source pointed to an address this server does not download from");
  }

  @Override
  public void close() throws IOException {
    client.close();
  }

  public record Fetched(int status, String contentType, URI finalUri) {}

  private record Hop(int status, String contentType, URI redirect) {}

  static final class BlockedAddressException extends UnknownHostException {
    BlockedAddressException(String host) {
      super("Blocked address for " + host);
    }
  }

  /** Resolves through the system resolver and refuses the host if any of its addresses is not allowed. */
  static final class CheckedResolver implements DnsResolver {
    private final AddressPolicy policy;

    CheckedResolver(AddressPolicy policy) {
      this.policy = policy;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
      InetAddress[] addresses = SystemDefaultDnsResolver.INSTANCE.resolve(host);
      if (addresses == null || addresses.length == 0) {
        throw new UnknownHostException(host);
      }
      for (InetAddress address : addresses) {
        if (!policy.allows(address)) {
          throw new BlockedAddressException(host);
        }
      }
      return addresses;
    }

    @Override
    public List<InetSocketAddress> resolve(String host, int port) throws UnknownHostException {
      List<InetSocketAddress> addresses = new ArrayList<>();
      for (InetAddress address : resolve(host)) {
        addresses.add(new InetSocketAddress(address, port));
      }
      return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
      return host;
    }
  }
}
