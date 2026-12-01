package com.ezclassify.rest.client;

/**
 * The Context holds no guide with the {@code guideId} the call named, a blank one included: a
 * {@code 404} with code {@code guide_not_found}. The Context and its scheme were found; only the
 * guide was not. It says nothing about the caller's access and leaves the client's cache in place.
 */
public final class GuideNotFoundException extends EzClassifyClientException {

  GuideNotFoundException(int statusCode, String message, String code, String detail) {
    super(statusCode, message, code, detail, null);
  }
}
