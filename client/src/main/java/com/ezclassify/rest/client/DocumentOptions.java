package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.DocumentResponseProfile;
import com.ezclassify.rest.contract.GuideDeterminationInput;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable choices for one document operation.
 *
 * <p>Null omits an option, and the server applies its own default.
 */
public final class DocumentOptions {
  private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

  private final GuideDeterminationInput determinations;
  private final DocumentResponseProfile responseProfile;
  private final String documentDate;

  private DocumentOptions(
      GuideDeterminationInput determinations,
      DocumentResponseProfile responseProfile,
      String documentDate) {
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

  @Override
  public boolean equals(Object other) {
    if (this == other) return true;
    if (!(other instanceof DocumentOptions that)) return false;
    return Objects.equals(determinations, that.determinations)
        && Objects.equals(responseProfile, that.responseProfile)
        && Objects.equals(documentDate, that.documentDate);
  }

  @Override
  public int hashCode() {
    return Objects.hash(determinations, responseProfile, documentDate);
  }

  @Override
  public String toString() {
    return "DocumentOptions[determinations="
        + determinations
        + ", responseProfile="
        + responseProfile
        + ", documentDate="
        + documentDate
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
     * @param value a real calendar date as {@code YYYY-MM-DD}, or null to omit it
     * @return this builder
     * @throws IllegalArgumentException if the value is not a real calendar date in that form
     */
    public Builder documentDate(String value) {
      if (value != null) requireDate(value);
      this.documentDate = value;
      return this;
    }

    /**
     * Snapshot these choices for an operation.
     *
     * @return immutable options
     */
    public DocumentOptions build() {
      return new DocumentOptions(determinations, responseProfile, documentDate);
    }
  }

  private static void requireDate(String value) {
    try {
      if (DATE.matcher(value).matches() && LocalDate.parse(value).toString().equals(value)) return;
    } catch (DateTimeException notADate) {
      // Reported below with the rest of the malformed forms.
    }
    throw new IllegalArgumentException("documentDate must be a calendar date as YYYY-MM-DD");
  }
}
