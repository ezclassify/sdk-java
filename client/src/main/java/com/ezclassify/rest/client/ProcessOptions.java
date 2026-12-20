package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.Assertion;
import com.ezclassify.rest.contract.MarkingDocument;
import com.ezclassify.rest.contract.ProcessingRole;
import java.util.List;
import java.util.Objects;

/**
 * Immutable choices for one process operation.
 *
 * <p>Null omits an option; empty lists and false remain explicit wire choices.
 */
public final class ProcessOptions {
  private final String inputFormat;
  private final String outputFormat;
  private final String scope;
  private final List<Assertion> assertions;
  private final ProcessingRole role;
  private final MarkingDocument document;
  private final List<String> outputs;
  private final List<String> suggestFor;
  private final List<String> evaluateConditions;

  private ProcessOptions(Builder builder) {
    this.inputFormat = builder.inputFormat;
    this.outputFormat = builder.outputFormat;
    this.scope = builder.scope;
    this.assertions = builder.assertions == null ? null : List.copyOf(builder.assertions);
    this.role = builder.role;
    this.document = OptionSnapshots.document(builder.document);
    this.outputs = builder.outputs == null ? null : List.copyOf(builder.outputs);
    this.suggestFor = builder.suggestFor == null ? null : List.copyOf(builder.suggestFor);
    this.evaluateConditions =
        builder.evaluateConditions == null ? null : List.copyOf(builder.evaluateConditions);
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
   * Additional facts supplied with the marking.
   *
   * @return the option, or null when omitted
   */
  public List<Assertion> assertions() {
    return assertions;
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

  /**
   * Output formats to render.
   *
   * @return the option, or null when omitted
   */
  public List<String> outputs() {
    return outputs;
  }

  /**
   * Categories to include in the suggestions.
   *
   * @return the option, or null when omitted
   */
  public List<String> suggestFor() {
    return suggestFor;
  }

  /**
   * Named conditions to evaluate in request order.
   *
   * @return the option, or null when omitted
   */
  public List<String> evaluateConditions() {
    return evaluateConditions;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof ProcessOptions that
        && Objects.equals(inputFormat, that.inputFormat)
        && Objects.equals(outputFormat, that.outputFormat)
        && Objects.equals(scope, that.scope)
        && Objects.equals(assertions, that.assertions)
        && Objects.equals(role, that.role)
        && Objects.equals(document, that.document)
        && Objects.equals(outputs, that.outputs)
        && Objects.equals(suggestFor, that.suggestFor)
        && Objects.equals(evaluateConditions, that.evaluateConditions);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        inputFormat,
        outputFormat,
        scope,
        assertions,
        role,
        document,
        outputs,
        suggestFor,
        evaluateConditions);
  }

  @Override
  public String toString() {
    return "ProcessOptions[inputFormat="
        + inputFormat
        + ", outputFormat="
        + outputFormat
        + ", scope="
        + scope
        + ", assertions="
        + assertions
        + ", role="
        + role
        + ", document="
        + document
        + ", outputs="
        + outputs
        + ", suggestFor="
        + suggestFor
        + ", evaluateConditions="
        + evaluateConditions
        + "]";
  }

  /**
   * Omit every optional choice.
   *
   * @return the default options
   */
  public static ProcessOptions defaults() {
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
    private List<Assertion> assertions;
    private ProcessingRole role;
    private MarkingDocument document;
    private List<String> outputs;
    private List<String> suggestFor;
    private List<String> evaluateConditions;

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
     * Additional facts supplied with the marking.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder assertions(List<Assertion> value) {
      this.assertions = value;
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
     * Output formats to render.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder outputs(List<String> value) {
      this.outputs = value;
      return this;
    }

    /**
     * Categories to include in the suggestions.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder suggestFor(List<String> value) {
      this.suggestFor = value;
      return this;
    }

    /**
     * Named conditions to evaluate in request order.
     *
     * @param value the option, or null to omit it
     * @return this builder
     */
    public Builder evaluateConditions(List<String> value) {
      this.evaluateConditions = value;
      return this;
    }

    /**
     * Builds the options with the choices supplied so far.
     *
     * @return an immutable snapshot of these options
     */
    public ProcessOptions build() {
      return new ProcessOptions(this);
    }
  }
}
