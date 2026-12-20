package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.ErrorDetail;

/**
 * The request ran past the deployment's time limit for one request, and the server stopped waiting
 * for its answer: a {@code 504}. Nothing from the request is returned.
 *
 * <p>This is the server's limit, not the client's. A call that runs past the client's own deadline
 * fails with status 0 instead. The same request may succeed when the server is less busy; one that
 * times out every time is too large for the deployment.
 */
public final class ServerTimeoutException extends EzClassifyClientException {

  ServerTimeoutException(
      int statusCode, String message, String code, ErrorDetail detail, String requestId) {
    super(statusCode, message, code, detail, null, requestId);
  }
}
