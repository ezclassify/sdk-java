package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.DocumentResponseProfile;
import com.ezclassify.rest.contract.GuideActor;
import com.ezclassify.rest.contract.GuideDeterminationInput;
import java.util.Objects;

/**
 * Immutable choices for one document operation.
 *
 * <p>Null omits an option, and the server applies its own default.
 */
public final class DocumentOptions {
  private final GuideDeterminationInput determinations;
  private final DocumentResponseProfile responseProfile;
  private final String documentDate;
  private final GuideActor actor;

  private DocumentOptions(
      GuideDeterminationInput determinations,
      DocumentResponseProfile responseProfile,
      String documentDate,
      GuideActor actor) {
    this.actor = actor;
    this.determinations = determinations;
    this.responseProfile = responseProfile;
    this.documentDate = documentDate;
  }

  /**
   * The accepted and rejected findings and manual selections the document already carries.
   *
   * @return the determinations, or null when omitted
   */
  public GuideDeterminationInput determinations() {
    return determinations;
  }

  /**
   * The detail projection of the answer.
   *
   * @return the profile, or null when omitted
   */
  public DocumentResponseProfile responseProfile() {
    return responseProfile;
  }

  /**
   * The document's date as {@code YYYY-MM-DD}, which a guide's duration in years counts from.
   *
   * @return the date, or null when omitted
   */
  public String documentDate() {
    return documentDate;
  }

  /**
   * The person applying guidance, as your application identified them, so a marking can name them.
   *
   * @return the actor, or null when omitted
   */
  public GuideActor actor() {
    return actor;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) return true;
    if (!(other instanceof DocumentOptions that)) return false;
    return Objects.equals(determinations, that.determinations)
        && Objects.equals(responseProfile, that.responseProfile)
        && Objects.equals(documentDate, that.documentDate)
        && Objects.equals(actor, that.actor);
  }

  @Override
  public int hashCode() {
    return Objects.hash(determinations, responseProfile, documentDate, actor);
  }

  @Override
  public String toString() {
    return "DocumentOptions[determinations="
        + determinations
        + ", responseProfile="
        + responseProfile
        + ", documentDate="
        + documentDate
        + ", actor="
        + actor
        + "]";
  }

  /**
   * Omit every optional choice.
   *
   * @return the default options
   */
  public static DocumentOptions defaults() {
    return builder().build();
  }

  /**
   * Start an operation-options builder.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /** Mutable builder whose build method returns an immutable snapshot. */
  public static final class Builder {
    private Builder() {}

    private GuideDeterminationInput determinations;
    private DocumentResponseProfile responseProfile;
    private String documentDate;
    private GuideActor actor;

    /**
     * The findings and manual selections already decided on this document.
     *
     * @param value the determinations, or null to omit them
     * @return this builder
     */
    public Builder determinations(GuideDeterminationInput value) {
      this.determinations = value;
      return this;
    }

    /**
     * The detail projection of the answer.
     *
     * @param value the profile, or null to leave it to the server
     * @return this builder
     */
    public Builder responseProfile(DocumentResponseProfile value) {
      this.responseProfile = value;
      return this;
    }

    /**
     * The document's date, which a guide's duration in years counts from. Without it such a
     * duration is not resolved.
     *
     * @param value the date as {@code YYYY-MM-DD}, sent as given, or null to omit it. The server
     *     refuses a value that is not a real calendar date with detail {@code
     *     invalid-document-date}.
     * @return this builder
     */
    public Builder documentDate(String value) {
      this.documentDate = value;
      return this;
    }

    /**
     * The person applying guidance, as your application identified them. The runtime judges it: it
     * refuses one it cannot name with detail {@code invalid-actor}.
     *
     * @param value the actor, sent as given, or null to omit it
     * @return this builder
     */
    public Builder actor(GuideActor value) {
      this.actor = value;
      return this;
    }

    /**
     * Snapshot these choices for an operation.
     *
     * @return immutable options
     */
    public DocumentOptions build() {
      return new DocumentOptions(determinations, responseProfile, documentDate, actor);
    }
  }
}
