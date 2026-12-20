package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.ErrorDetail;

/**
 * The request body is larger than the deployment accepts: a {@code 413} with code {@code
 * BODY_LIMIT}. Each deployment sets its own size limit, separately for marking operations and for
 * document operations. Send less, such as fewer entries or a shorter document.
 */
public final class BodyLimitException extends EzClassifyClientException {

  BodyLimitException(
      int statusCode, String message, String code, ErrorDetail detail, String requestId) {
    super(statusCode, message, code, detail, null, requestId);
  }
}
