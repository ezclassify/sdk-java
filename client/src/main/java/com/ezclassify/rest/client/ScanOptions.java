package com.ezclassify.rest.client;

import java.util.List;
import java.util.Objects;

/**
 * Immutable choices for one scan operation.
 *
 * <p>Null omits an option.
 */
public final class ScanOptions {
  private final String inputFormat;
  private final String outputFormat;
  private final String documentWhole;
  private final List<String> documentParts;

  private ScanOptions(
      String inputFormat, String outputFormat, String documentWhole, List<String> documentParts) {
    this.inputFormat = inputFormat;
    this.outputFormat = outputFormat;
    this.documentWhole = documentWhole;
    this.documentParts = documentParts == null ? null : List.copyOf(documentParts);
  }

  /**
   * The declared input view or form; null lets the server recognize it.
   *
   * @return the option, or null when omitted
   */
  public String inputFormat() {
    return inputFormat;
  }

  /**
   * The declared output address; null uses the server default.
   *
   * @return the option, or null when omitted
   */
  public String outputFormat() {
    return outputFormat;
  }

  /**
   * The document's whole marking when it sits outside the scanned text; null when the document has
   * none outside it.
   *
   * @return the option, or null when omitted
   */
  public String documentWhole() {
    return documentWhole;
  }

  /**
   * The part markings the document holds outside the scanned text; null when it holds none.
   *
   * @return the option, or null when omitted
   */
  public List<String> documentParts() {
    return documentParts;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) return true;
    if (!(other instanceof ScanOptions that)) return false;
    return Objects.equals(inputFormat, that.inputFormat)
        && Objects.equals(outputFormat, that.outputFormat)
        && Objects.equals(documentWhole, that.documentWhole)
        && Objects.equals(documentParts, that.documentParts);
  }

  @Override
  public int hashCode() {
    return Objects.hash(inputFormat, outputFormat, documentWhole, documentParts);
  }

  @Override
  public String toString() {
    return "ScanOptions[inputFormat="
        + inputFormat
        + ", outputFormat="
        + outputFormat
        + ", documentWhole="
        + documentWhole
        + ", documentParts="
        + documentParts
        + "]";
  }

  /**
   * Omit every optional choice.
   *
   * @return the default options
   */
  public static ScanOptions defaults() {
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

    private String inputFormat;
    private String outputFormat;
    private String documentWhole;
    private List<String> documentParts;

    /**
     * The declared input view or form; null lets the server recognize it.
     *
     * @param value the option value, or null to omit it
     * @return this builder
     */
    public Builder inputFormat(String value) {
      this.inputFormat = value;
      return this;
    }

    /**
     * The declared output address; null uses the server default.
     *
     * @param value the option value, or null to omit it
     * @return this builder
     */
    public Builder outputFormat(String value) {
      this.outputFormat = value;
      return this;
    }

    /**
     * The document's whole marking, for text that is one piece of a larger document whose whole
     * marking sits elsewhere, such as in a header field. It decides only whether a part marking is
     * required, and so what the result reports as unmarked; it is not scanned. Null means the
     * document has no whole marking outside the text.
     *
     * @param value the option value, or null to omit it
     * @return this builder
     */
    public Builder documentWhole(String value) {
      this.documentWhole = value;
      return this;
    }

    /**
     * The part markings the document holds outside the scanned text, such as those in sibling
     * fields. Like {@link #documentWhole(String)}, they decide only whether a part marking is
     * required and are not scanned. Null means the document holds no part outside the text.
     *
     * @param value the option value, or null to omit it
     * @return this builder
     */
    public Builder documentParts(List<String> value) {
      this.documentParts = value;
      return this;
    }

    /**
     * Snapshot these choices for an operation.
     *
     * @return immutable options
     */
    public ScanOptions build() {
      return new ScanOptions(inputFormat, outputFormat, documentWhole, documentParts);
    }
  }
}
