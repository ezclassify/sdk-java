package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.ErrorDetail;

/**
 * The Context holds no guide with the {@code guideId} the call named, a blank one included: a
 * {@code 404} with code {@code NOT_FOUND} and resource kind {@code guide}. The Context and its
 * scheme were found; only the guide was not. It says nothing about the caller's access and leaves
 * the client's cache in place.
 */
public final class GuideNotFoundException extends EzClassifyClientException {

  GuideNotFoundException(
      int statusCode, String message, String code, ErrorDetail detail, String requestId) {
    super(statusCode, message, code, detail, null, requestId);
  }
}
