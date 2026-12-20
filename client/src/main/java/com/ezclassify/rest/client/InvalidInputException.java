package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.ErrorDetail;

/**
 * A request with code {@code INVALID_INPUT}. Status 400 indicates a server refusal. A local refusal
 * of malformed Unicode carries status zero and reason {@code invalid-unicode}. The error detail can
 * identify a request member by JSON Pointer or a named parameter.
 */
public final class InvalidInputException extends EzClassifyClientException {

  InvalidInputException(
      int statusCode, String message, String code, ErrorDetail detail, String requestId) {
    super(statusCode, message, code, detail, null, requestId);
  }
}
