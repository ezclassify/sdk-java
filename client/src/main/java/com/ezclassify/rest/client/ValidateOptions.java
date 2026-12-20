package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.MarkingDocument;
import com.ezclassify.rest.contract.ProcessingRole;
import java.util.Objects;

/**
 * Immutable choices for one validate operation.
 *
 * <p>Null omits an option; empty lists and false remain explicit wire choices.
 */
public final class ValidateOptions {
  private final String inputFormat;
  private final String outputFormat;
  private final String scope;
  private final ProcessingRole role;
  private final MarkingDocument document;

  private ValidateOptions(Builder builder) {
    this.inputFormat = builder.inputFormat;
    this.outputFormat = builder.outputFormat;
    this.scope = builder.scope;
    this.role = builder.role;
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
   * Judge only this scheme scope. Omit it to judge the complete marking.
   *
   * @return the option, or null when omitted
   */
  public String scope() {
    return scope;
  }

  /**
   * Whether the marking is a whole or a part.
   *
   * @return the option, or null when omitted
   */
  public ProcessingRole role() {
    return role;
  }

  /**
   * The containing whole or the parts of this whole. An empty parts list requests document
   * judgment.
   *
   * @return the option, or null when omitted
   */
  public MarkingDocument document() {
    return document;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof ValidateOptions that
        && Objects.equals(inputFormat, that.inputFormat)
        && Objects.equals(outputFormat, that.outputFormat)
        && Objects.equals(scope, that.scope)
        && Objects.equals(role, that.role)
        && Objects.equals(document, that.document);
  }

  @Override
  public int hashCode() {
    return Objects.hash(inputFormat, outputFormat, scope, role, document);
  }

  @Override
  public String toString() {
    return "ValidateOptions[inputFormat="
        + inputFormat
        + ", outputFormat="
        + outputFormat
        + ", scope="
        + scope
        + ", role="
        + role
        + ", document="
        + document
        + "]";
  }

  /**
   * Omit every optional choice.
   *
   * @return the default options
   */
  public static ValidateOptions defaults() {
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
    private String scope;
    private ProcessingRole role;
    private MarkingDocument document;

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
     * Judge only this scheme scope. Omit it to judge the complete marking.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder scope(String value) {
      this.scope = value;
      return this;
    }

    /**
     * Whether the marking is a whole or a part.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder role(ProcessingRole value) {
      this.role = value;
      return this;
    }

    /**
     * The containing whole or the parts of this whole. An empty parts list requests document
     * judgment.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder document(MarkingDocument value) {
      this.document = value;
      return this;
    }

    /**
     * Builds the options with the choices supplied so far.
     *
     * @return an immutable snapshot of these options
     */
    public ValidateOptions build() {
      return new ValidateOptions(this);
    }
  }
}
