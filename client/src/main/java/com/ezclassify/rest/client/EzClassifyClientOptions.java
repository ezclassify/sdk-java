package com.ezclassify.rest.client;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * HTTP options for an {@link EzClassifyClient}: headers sent on every request, and a listener that
 * sees the status and headers of every response.
 *
 * <p>The listener is how a host reads what the runtime reports in response headers, such as the
 * {@code x-request-id} it assigns each request, to correlate its own logs with the runtime's:
 *
 * <pre>{@code
 * EzClassifyClientOptions options =
 *     EzClassifyClientOptions.builder()
 *         .header("x-tenant", "north")
 *         .responseListener(
 *             response ->
 *                 response.headers().firstValue("x-request-id")
 *                     .ifPresent(id -> MDC.put("ezclassifyRequestId", id)))
 *         .build();
 * try (EzClassifyClient client = new EzClassifyClient(baseUrl, credentials, options)) {
 *   client.context("my-context").scheme().validate("TEXT");
 * }
 * }</pre>
 *
 * <p>The client owns {@code Accept}, {@code Content-Type}, {@code x-ezclassify-context-token} and
 * {@code x-ezclassify-application-id}; set the last two with {@link RestClientCredentials}. A
 * header the JDK transport manages itself, such as {@code Host} or {@code Content-Length}, cannot
 * be set either. {@code Authorization} is the caller's to set only when the credentials carry no
 * access token, for a deployment that authenticates callers some other way; the client refuses to
 * construct with both. Header names are case-insensitive, and a later value for the same name
 * replaces an earlier one.
 *
 * <p>Instances are immutable and may be shared by any number of clients.
 */
public final class EzClassifyClientOptions {

  private static final String AUTHORIZATION = "authorization";

  /** Headers the client always sets itself, lowercased. */
  private static final Set<String> CLIENT_HEADERS =
      Set.of("accept", "content-type", "x-ezclassify-context-token", "x-ezclassify-application-id");

  private static final EzClassifyClientOptions DEFAULTS =
      new EzClassifyClientOptions(Map.of(), null);

  /**
   * The responses a call has received but not yet shown to the listener, or null outside a call
   * that has a listener. See {@link #notifying}.
   */
  private static final ThreadLocal<List<HttpResponse.ResponseInfo>> UNDELIVERED =
      new ThreadLocal<>();

  /** Lowercased name to value, in the order the caller set them. */
  private final Map<String, String> headers;

  private final Consumer<HttpResponse.ResponseInfo> responseListener;

  private EzClassifyClientOptions(
      Map<String, String> headers, Consumer<HttpResponse.ResponseInfo> responseListener) {
    this.headers = headers;
    this.responseListener = responseListener;
  }

  /**
   * Options that add no headers and observe no responses.
   *
   * @return the default options
   */
  public static EzClassifyClientOptions defaults() {
    return DEFAULTS;
  }

  /**
   * Start building options.
   *
   * @return an empty builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Show the header names and whether a listener is set. Header values are never shown, since a
   * caller-owned {@code Authorization} or a tenant header can be sensitive.
   *
   * @return the configured header names and listener presence
   */
  @Override
  public String toString() {
    return "EzClassifyClientOptions[headers="
        + headers.keySet()
        + ", responseListener="
        + (responseListener == null ? "none" : "set")
        + "]";
  }

  /** Builder for {@link EzClassifyClientOptions}. Not thread-safe; {@link #build} copies. */
  public static final class Builder {
    private final Map<String, String> headers = new LinkedHashMap<>();
    private Consumer<HttpResponse.ResponseInfo> responseListener;

    private Builder() {}

    /**
     * Send a header on every request the client makes, health checks included.
     *
     * @param name header name
     * @param value header value
     * @return this builder
     * @throws IllegalArgumentException when either is null, the name is not a valid header name,
     *     the value is not a valid header value, or the client or the JDK transport owns the name.
     *     The message names the header but never repeats its value
     */
    public Builder header(String name, String value) {
      if (name == null || value == null) {
        throw new IllegalArgumentException("header name and value must not be null");
      }
      String key = name.toLowerCase(Locale.ROOT);
      if (CLIENT_HEADERS.contains(key)) {
        throw new IllegalArgumentException(
            "header " + name + " is set by the client; it cannot be a default header");
      }
      try {
        // The JDK checks the name and value grammar and refuses the headers it manages itself.
        HttpRequest.newBuilder().header(name, value);
      } catch (IllegalArgumentException refused) {
        // Its message can carry the value, so it is neither repeated nor kept as the cause.
        throw new IllegalArgumentException(
            "header " + name + " is not a header the client can send");
      }
      headers.put(key, value);
      return this;
    }

    /**
     * Observe every HTTP response the client receives: its status, headers and protocol version,
     * for a success and for an error status alike. A call answered from the response cache or by
     * another caller's request in flight receives no response of its own, and neither does a call
     * that fails before a response arrives.
     *
     * <p>The listener runs on the thread that made the call, before the call returns or throws, so
     * it can use that thread's logging context. Calls on several threads invoke it concurrently, so
     * it must be thread-safe. It runs after the client has settled any state other callers wait on,
     * so a slow listener holds up only its own call. An exception it throws reaches that caller;
     * when the call failed as well, the call's failure is thrown with the listener's exception
     * suppressed on it.
     *
     * @param listener receives each response's status and headers; {@code null} for none
     * @return this builder
     */
    public Builder responseListener(Consumer<HttpResponse.ResponseInfo> listener) {
      this.responseListener = listener;
      return this;
    }

    /**
     * Build the options.
     *
     * @return immutable options holding a copy of the configured headers
     */
    public EzClassifyClientOptions build() {
      return new EzClassifyClientOptions(
          Collections.unmodifiableMap(new LinkedHashMap<>(headers)), responseListener);
    }
  }

  /**
   * Refuse options that would replace a header the credentials put on the wire.
   *
   * @throws IllegalArgumentException when the options set {@code Authorization} and the credentials
   *     carry an access token
   */
  void requireCompatible(RestClientCredentials credentials) {
    if (credentials.accessToken() != null && headers.containsKey(AUTHORIZATION)) {
      throw new IllegalArgumentException(
          "Authorization is set by the credentials' access token; it cannot also be a default"
              + " header");
    }
  }

  /** Whether the options carry a credential, which drives the plaintext-transport check. */
  boolean carriesCredential() {
    return headers.containsKey(AUTHORIZATION);
  }

  /** Add the default headers. Call before the client sets its own. */
  void apply(HttpRequest.Builder request) {
    headers.forEach(request::setHeader);
  }

  /**
   * Run one call, showing the listener every response it receives once the call has finished. A
   * call nested inside another adds its responses to the outer one's, so nothing is shown while the
   * outer call still holds a read other callers may be waiting on.
   */
  <T> T notifying(Supplier<T> call) {
    if (responseListener == null || UNDELIVERED.get() != null) return call.get();
    List<HttpResponse.ResponseInfo> received = new ArrayList<>();
    UNDELIVERED.set(received);
    T result;
    try {
      result = call.get();
    } catch (RuntimeException | Error failure) {
      UNDELIVERED.remove();
      for (HttpResponse.ResponseInfo response : received) {
        try {
          responseListener.accept(response);
        } catch (RuntimeException | Error listenerFailure) {
          failure.addSuppressed(listenerFailure);
        }
      }
      throw failure;
    }
    UNDELIVERED.remove();
    for (HttpResponse.ResponseInfo response : received) responseListener.accept(response);
    return result;
  }

  /** Record a response for the listener of the call in progress on this thread. */
  void received(HttpResponse<?> response) {
    List<HttpResponse.ResponseInfo> received = UNDELIVERED.get();
    if (received == null) return;
    received.add(new Received(response.statusCode(), response.headers(), response.version()));
  }

  /** The listener's view of a response: what arrived before the body. */
  private record Received(int statusCode, HttpHeaders headers, HttpClient.Version version)
      implements HttpResponse.ResponseInfo {}
}
