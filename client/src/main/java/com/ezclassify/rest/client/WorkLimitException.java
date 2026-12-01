package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.RecognitionLimit;

/**
 * The call reached the deployment's work ceiling before it could produce a complete result: a
 * {@code 413} with code {@code WORK_LIMIT}. Nothing is returned, never a partial or invalid answer.
 * The same request gets the same answer; send less, such as fewer entries or a shorter document.
 *
 * <p>A scheme scan is the exception: one that reaches the ceiling while reading answers with what
 * it read and reports how far it got in its {@code limits}, so only a format name too long to read
 * refuses a scan this way.
 */
public final class WorkLimitException extends EzClassifyClientException {

  /** The prefix the server writes before the limit in {@code detail}. */
  private static final String DETAIL_PREFIX = "workLimit: ";

  /** The ceiling the call reached, or {@code null} when the server did not name one. */
  private final RecognitionLimit limit;

  WorkLimitException(int statusCode, String message, String code, String detail) {
    super(statusCode, message, code, detail, null);
    this.limit =
        detail != null && detail.startsWith(DETAIL_PREFIX)
            ? RecognitionLimit.fromString(detail.substring(DETAIL_PREFIX.length()))
            : null;
  }

  /**
   * The ceiling the call reached, read from the server's {@code detail}. A limit this SDK version
   * does not know keeps its wire token, with {@link RecognitionLimit.Value#UNKNOWN} as its value.
   *
   * @return the limit the call reached, or {@code null} when the server did not name one
   */
  public RecognitionLimit limit() {
    return limit;
  }
}
