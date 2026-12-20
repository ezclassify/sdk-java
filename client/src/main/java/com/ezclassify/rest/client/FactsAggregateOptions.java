package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.MarkingInput;
import com.ezclassify.rest.contract.ProcessingRole;
import java.util.Objects;

/**
 * Immutable choices for one facts-based aggregate operation.
 *
 * <p>Null omits an option; empty lists and false remain explicit wire choices.
 */
public final class FactsAggregateOptions {
  private final String outputFormat;
  private final String scope;
  private final ProcessingRole role;
  private final MarkingInput whole;

  private FactsAggregateOptions(Builder builder) {
    this.outputFormat = builder.outputFormat;
    this.scope = builder.scope;
    this.role = builder.role;
    this.whole = OptionSnapshots.whole(builder.whole);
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
   * Contributor role. Omit it to aggregate wholes.
   *
   * @return the option, or null when omitted
   */
  public ProcessingRole role() {
    return role;
  }

  /**
   * The whole containing these parts, as text, assertions or both.
   *
   * @return the option, or null when omitted
   */
  public MarkingInput whole() {
    return whole;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof FactsAggregateOptions that
        && Objects.equals(outputFormat, that.outputFormat)
        && Objects.equals(scope, that.scope)
        && Objects.equals(role, that.role)
        && Objects.equals(whole, that.whole);
  }

  @Override
  public int hashCode() {
    return Objects.hash(outputFormat, scope, role, whole);
  }

  @Override
  public String toString() {
    return "FactsAggregateOptions[outputFormat="
        + outputFormat
        + ", scope="
        + scope
        + ", role="
        + role
        + ", whole="
        + whole
        + "]";
  }

  /**
   * Omit every optional choice.
   *
   * @return the default options
   */
  public static FactsAggregateOptions defaults() {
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

    private String outputFormat;
    private String scope;
    private ProcessingRole role;
    private MarkingInput whole;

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
     * Contributor role. Omit it to aggregate wholes.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder role(ProcessingRole value) {
      this.role = value;
      return this;
    }

    /**
     * The whole containing these parts, as text, assertions or both.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder whole(MarkingInput value) {
      this.whole = value;
      return this;
    }

    /**
     * Builds the options with the choices supplied so far.
     *
     * @return an immutable snapshot of these options
     */
    public FactsAggregateOptions build() {
      return new FactsAggregateOptions(this);
    }
  }
}
