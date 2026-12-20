package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.ErrorDetail;
import java.time.Duration;

/**
 * The server cannot answer right now: a {@code 503}. Either it is already handling as many requests
 * as the deployment allows and turned this one away before reading it, in which case {@link
 * #retryAfter()} says how long to wait, or a source the Context resolves from is temporarily
 * unavailable, in which case {@link #retryAfter()} may be {@code null}. The message says which.
 * Either way the same request may succeed later.
 *
 * <p>The client never waits or retries on its own; the caller decides whether and when to send the
 * request again.
 */
public final class ServiceUnavailableException extends EzClassifyClientException {

  ServiceUnavailableException(
      int statusCode,
      String message,
      String code,
      ErrorDetail detail,
      Duration retryAfter,
      String requestId) {
    super(statusCode, message, code, detail, retryAfter, requestId);
  }
}
