package com.ezclassify.rest.client;

/**
 * The server refused the request as invalid: a {@code 400} with code {@code INVALID_INPUT}. The
 * input could not be read, the request carried something the operation does not declare, or an
 * object in the body named a key twice. {@link #detail()} names what was refused when the server
 * can say, such as {@code query: limit} or {@code body/options: parts}.
 *
 * <p>The same request is refused the same way every time; change the request, not the timing.
 */
public final class InvalidInputException extends EzClassifyClientException {

  InvalidInputException(int statusCode, String message, String code, String detail) {
    super(statusCode, message, code, detail, null);
  }
}
