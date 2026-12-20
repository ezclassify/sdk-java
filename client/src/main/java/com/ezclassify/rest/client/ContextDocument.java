package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.ContextDocumentAuditResult;
import com.ezclassify.rest.contract.ContextDocumentDecisionResult;
import com.ezclassify.rest.contract.ErrorDetail;
import com.ezclassify.rest.contract.GuideActor;
import com.ezclassify.rest.contract.GuideFindingDetermination;
import com.ezclassify.rest.contract.Utf8Offsets;
import com.google.gson.JsonObject;

/**
 * Document operations bound to one immutable server-resolved Context composition. The client
 * refuses unpaired surrogates before transport with {@link InvalidInputException}, code {@code
 * INVALID_INPUT}, reason {@code invalid-unicode} and status zero.
 */
public final class ContextDocument {
  private final EzClassifyContext ctx;

  ContextDocument(EzClassifyContext ctx) {
    this.ctx = ctx;
  }

  /**
   * Audits a document, leaving every choice to the server.
   *
   * @param text exact document text
   * @return resolved Context envelope containing the structural and guide audit
   */
  public ContextDocumentAuditResult audit(String text) {
    return audit(text, DocumentOptions.defaults());
  }

  /**
   * Audits a document using the choices the options carry. A choice the options leave out is left
   * to the server.
   *
   * @param text exact document text
   * @param options determinations already made, the response projection, the document's date and
   *     the person applying guidance
   * @return resolved Context envelope containing the structural and guide audit
   * @throws IllegalArgumentException if the text or the options are null
   * @throws InvalidInputException if the server refuses the request, such as an actor it cannot
   *     name (detail {@code invalid-actor}) or a document date that is not a real calendar date
   *     (detail {@code invalid-document-date})
   */
  public ContextDocumentAuditResult audit(String text, DocumentOptions options) {
    Args.required(options, "options");
    return ctx.postTyped(
        "document/audit", body(text, options.actor(), options), ContextDocumentAuditResult.class);
  }

  /**
   * Records one person's decision on a guide finding and answers with the audit that decision leads
   * to. The decision replaces any determination on the same finding.
   *
   * <p>The call is never cached: the request is what puts the decision in the runtime's audit log,
   * and the result's {@code recorded} says whether it got there. It is sent exactly once. After a
   * transport failure it throws instead of sending the decision again, because the server may
   * already have written the record; ask again only when a second record is wanted. It ends within
   * the client's request timeout.
   *
   * @param text exact document text the decision was made on
   * @param determination the finding and whether it applies
   * @param actor the person deciding, as your application identified them
   * @return resolved Context envelope with the record, whether it was recorded, and the audit
   * @throws IllegalArgumentException if an argument is null
   * @throws InvalidInputException if the server refuses the decision, such as a finding the
   *     document does not hold (detail {@code unknown-finding}), an actor it cannot name (detail
   *     {@code invalid-actor}), a document date that is not a real calendar date (detail {@code
   *     invalid-document-date}) or a reason it will not record (detail {@code invalid-reason})
   */
  public ContextDocumentDecisionResult decide(
      String text, GuideFindingDetermination determination, GuideActor actor) {
    return decide(text, determination, actor, DocumentOptions.defaults());
  }

  /**
   * As {@link #decide(String, GuideFindingDetermination, GuideActor)}, with the choices the options
   * carry.
   *
   * @param text exact document text the decision was made on
   * @param determination the finding and whether it applies
   * @param actor the person deciding, as your application identified them
   * @param options determinations already made on other findings, the response projection and the
   *     document's date; the person deciding is the {@code actor} argument, so the options must not
   *     name one
   * @return resolved Context envelope with the record, whether it was recorded, and the audit
   * @throws IllegalArgumentException if an argument is null, the options name an actor, or the text
   *     is not valid Unicode
   * @throws InvalidInputException if the server refuses the decision, for any of the reasons given
   *     for {@link #decide(String, GuideFindingDetermination, GuideActor)}
   */
  public ContextDocumentDecisionResult decide(
      String text,
      GuideFindingDetermination determination,
      GuideActor actor,
      DocumentOptions options) {
    Args.required(determination, "determination");
    Args.required(actor, "actor");
    Args.required(options, "options");
    if (options.actor() != null) {
      throw new IllegalArgumentException("options must not name an actor; decide takes it");
    }
    JsonObject body = body(text, actor, options);
    Json.put(body, "determination", WireJson.toTree(determination));
    return ctx.postTyped("document/decision", body, ContextDocumentDecisionResult.class);
  }

  /** The request members the audit and the decision share. */
  private static JsonObject body(String text, GuideActor actor, DocumentOptions options) {
    Args.required(text, "text");
    try {
      Utf8Offsets.requireValidUnicode(text);
    } catch (IllegalArgumentException malformed) {
      throw new InvalidInputException(
          0,
          "Document text is not a valid Unicode scalar sequence.",
          "INVALID_INPUT",
          new ErrorDetail("invalid-unicode", "/text", null, null, null),
          null);
    }
    JsonObject body = new JsonObject();
    Json.put(body, "text", text);
    if (options.determinations() != null) {
      Json.put(body, "guideDeterminations", WireJson.toTree(options.determinations()));
    }
    if (options.responseProfile() != null) {
      Json.put(body, "responseProfile", options.responseProfile().toWire());
    }
    if (options.documentDate() != null) Json.put(body, "documentDate", options.documentDate());
    if (actor != null) Json.put(body, "actor", WireJson.toTree(actor));
    return body;
  }
}
