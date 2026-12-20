package com.ezclassify.rest.client;

import java.util.Objects;

/**
 * Immutable choices for one suggest operation.
 *
 * <p>Null omits an option; empty lists and false remain explicit wire choices.
 */
public final class SuggestOptions {
  private final String inputFormat;
  private final String outputFormat;
  private final String scope;
  private final String filter;
  private final Boolean includeGated;

  private SuggestOptions(
      String inputFormat, String outputFormat, String scope, String filter, Boolean includeGated) {
    this.inputFormat = inputFormat;
    this.outputFormat = outputFormat;
    this.scope = scope;
    this.filter = filter;
    this.includeGated = includeGated;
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
   * The scheme scope to judge. Omit it to judge the complete marking.
   *
   * @return the option, or null when omitted
   */
  public String scope() {
    return scope;
  }

  /**
   * Text to narrow the available suggestions.
   *
   * @return the option, or null when omitted
   */
  public String filter() {
    return filter;
  }

  /**
   * Whether to include choices with unmet prerequisites; null uses the server default.
   *
   * @return the option, or null when omitted
   */
  public Boolean includeGated() {
    return includeGated;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) return true;
    if (!(other instanceof SuggestOptions that)) return false;
    return Objects.equals(inputFormat, that.inputFormat)
        && Objects.equals(outputFormat, that.outputFormat)
        && Objects.equals(scope, that.scope)
        && Objects.equals(filter, that.filter)
        && Objects.equals(includeGated, that.includeGated);
  }

  @Override
  public int hashCode() {
    return Objects.hash(inputFormat, outputFormat, scope, filter, includeGated);
  }

  @Override
  public String toString() {
    return "SuggestOptions[inputFormat="
        + inputFormat
        + ", outputFormat="
        + outputFormat
        + ", scope="
        + scope
        + ", filter="
        + filter
        + ", includeGated="
        + includeGated
        + "]";
  }

  /**
   * Omit every optional choice.
   *
   * @return the default options
   */
  public static SuggestOptions defaults() {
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
    private String filter;
    private Boolean includeGated;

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
     * The scheme scope to judge. Omit it to judge the complete marking.
     *
     * @param value the option value, or null to omit it
     * @return this builder
     */
    public Builder scope(String value) {
      this.scope = value;
      return this;
    }

    /**
     * Text to narrow the available suggestions.
     *
     * @param value the option value, or null to omit it
     * @return this builder
     */
    public Builder filter(String value) {
      this.filter = value;
      return this;
    }

    /**
     * Whether to include choices with unmet prerequisites; null uses the server default.
     *
     * @param value the option value, or null to omit it
     * @return this builder
     */
    public Builder includeGated(Boolean value) {
      this.includeGated = value;
      return this;
    }

    /**
     * Snapshot these choices for an operation.
     *
     * @return immutable options
     */
    public SuggestOptions build() {
      return new SuggestOptions(inputFormat, outputFormat, scope, filter, includeGated);
    }
  }
}
