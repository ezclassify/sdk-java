package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.ScanDocumentMarkings;
import java.util.Objects;

/**
 * Immutable choices for one scan operation.
 *
 * <p>Null omits an option.
 */
public final class ScanOptions {
  private final String inputFormat;
  private final String outputFormat;
  private final ScanDocumentMarkings document;

  private ScanOptions(Builder builder) {
    this.inputFormat = builder.inputFormat;
    this.outputFormat = builder.outputFormat;
    this.document = OptionSnapshots.document(builder.document);
  }

  /**
   * The format to read, or null for recognition.
   *
   * @return the option, or null when omitted
   */
  public String inputFormat() {
    return inputFormat;
  }

  /**
   * The format to render, or null for the scheme default.
   *
   * @return the option, or null when omitted
   */
  public String outputFormat() {
    return outputFormat;
  }

  /**
   * The other markings in the document.
   *
   * @return the option, or null when omitted
   */
  public ScanDocumentMarkings document() {
    return document;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof ScanOptions that
        && Objects.equals(inputFormat, that.inputFormat)
        && Objects.equals(outputFormat, that.outputFormat)
        && Objects.equals(document, that.document);
  }

  @Override
  public int hashCode() {
    return Objects.hash(inputFormat, outputFormat, document);
  }

  @Override
  public String toString() {
    return "ScanOptions[inputFormat="
        + inputFormat
        + ", outputFormat="
        + outputFormat
        + ", document="
        + document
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
    private ScanDocumentMarkings document;

    /**
     * The format to read, or null for recognition.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder inputFormat(String value) {
      this.inputFormat = value;
      return this;
    }

    /**
     * The format to render, or null for the scheme default.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder outputFormat(String value) {
      this.outputFormat = value;
      return this;
    }

    /**
     * The other markings in the document.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder document(ScanDocumentMarkings value) {
      this.document = value;
      return this;
    }

    /**
     * Builds the options with the choices supplied so far.
     *
     * @return an immutable snapshot of these options
     */
    public ScanOptions build() {
      return new ScanOptions(this);
    }
  }
}
