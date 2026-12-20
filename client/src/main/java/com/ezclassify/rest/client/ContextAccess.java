package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.AccessDecision;
import com.ezclassify.rest.contract.AccessRequirementsDescription;
import com.ezclassify.rest.contract.AccessRuleDescription;
import com.ezclassify.rest.contract.Assertion;
import com.ezclassify.rest.contract.ContextAccessDecisionResult;
import com.ezclassify.rest.contract.ContextAccessRequirementsResult;
import com.ezclassify.rest.contract.MarkingInput;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;

/** Access-control operations bound to one immutable server-resolved Context composition. */
public final class ContextAccess {
  private final EzClassifyContext ctx;

  ContextAccess(EzClassifyContext ctx) {
    this.ctx = ctx;
  }

  /**
   * Checks immutable subject attributes, supplied as a map, against structured target assertions.
   *
   * <p>A host holding subject attributes as a map can supply them directly without serializing them
   * to JSON first.
   *
   * @param assertions assertions describing the trusted target
   * @param userAttributes subject attributes
   * @return access decision with the outcome of each rule and a reason for every denial
   * @throws IllegalArgumentException if either argument is null
   */
  public ContextAccessDecisionResult check(
      List<Assertion> assertions, Map<String, Object> userAttributes) {
    return check(assertions, userAttributes, null);
  }

  /**
   * Checks immutable subject attributes, supplied as a map, against structured target assertions,
   * with environment attributes for the evaluation.
   *
   * @param assertions assertions describing the trusted target
   * @param userAttributes subject attributes
   * @param environment environment attributes, or {@code null} for none
   * @return access decision with the outcome of each rule and a reason for every denial
   * @throws IllegalArgumentException if {@code assertions} or {@code userAttributes} is null
   */
  public ContextAccessDecisionResult check(
      List<Assertion> assertions,
      Map<String, Object> userAttributes,
      Map<String, Object> environment) {
    return check(
        new MarkingInput(null, Args.requiredList(assertions, "assertions")),
        userAttributes,
        environment);
  }

  /**
   * Checks immutable subject attributes, supplied as a map, against a trusted marking target.
   *
   * @param marking marking to normalize through the Context scheme
   * @param userAttributes subject attributes
   * @return access decision with the outcome of each rule and a reason for every denial
   * @throws IllegalArgumentException if either argument is null
   */
  public ContextAccessDecisionResult checkByMarking(
      String marking, Map<String, Object> userAttributes) {
    return checkByMarking(marking, userAttributes, null);
  }

  /**
   * Checks immutable subject attributes, supplied as a map, against a trusted marking target, with
   * environment attributes for the evaluation.
   *
   * @param marking marking to normalize through the Context scheme
   * @param userAttributes subject attributes
   * @param environment environment attributes, or {@code null} for none
   * @return access decision with the outcome of each rule and a reason for every denial
   * @throws IllegalArgumentException if {@code marking} or {@code userAttributes} is null
   */
  public ContextAccessDecisionResult checkByMarking(
      String marking, Map<String, Object> userAttributes, Map<String, Object> environment) {
    return check(
        new MarkingInput(Args.required(marking, "marking"), null), userAttributes, environment);
  }

  /**
   * Checks a marking given as text, assertions or both.
   *
   * @param target the trusted marking
   * @param userAttributes the subject attributes
   * @param environment additional attributes, or null
   * @return the decision and rule outcomes
   * @throws IllegalArgumentException when the target or user attributes are missing
   */
  public ContextAccessDecisionResult check(
      MarkingInput target, Map<String, Object> userAttributes, Map<String, Object> environment) {
    Args.required(target, "target");
    Args.required(userAttributes, "userAttributes");
    if (target.marking() == null && target.assertions() == null)
      throw new IllegalArgumentException("marking or assertions is required");
    JsonObject body = WireJson.toTree(target).getAsJsonObject();
    Json.put(body, "userAttributes", WireJson.toTree(userAttributes));
    if (environment != null) Json.put(body, "environment", WireJson.toTree(environment));
    return decision(body);
  }

  /** Send a prepared access-check body and project the Context envelope. */
  private ContextAccessDecisionResult decision(JsonObject body) {
    return ContextJson.project(
        ctx.postResult(
            "access/check", body, value -> WireJson.fromTree(value, AccessDecision.class)),
        ContextAccessDecisionResult::new);
  }

  /**
   * Describes immutable-policy requirements for a marking target.
   *
   * @param marking trusted marking target
   * @return normalized target and qualified policy requirements
   */
  public ContextAccessRequirementsResult describeRequirements(String marking) {
    return describeRequirements(marking, null);
  }

  /**
   * Describes immutable-policy requirements for a structured assertion target.
   *
   * @param assertions trusted structured assertion target
   * @return normalized target and qualified policy requirements
   */
  public ContextAccessRequirementsResult describeRequirements(List<Assertion> assertions) {
    return describeRequirements(null, assertions);
  }

  /**
   * Describes immutable-policy requirements after merging marking and structured target forms.
   *
   * @param marking optional trusted marking target
   * @param assertions optional structured assertions merged with the marking
   * @return normalized target and qualified policy requirements
   */
  public ContextAccessRequirementsResult describeRequirements(
      String marking, List<Assertion> assertions) {
    if (marking == null && (assertions == null || assertions.isEmpty())) {
      throw new IllegalArgumentException("marking or assertions is required");
    }
    JsonObject body = new JsonObject();
    Json.put(body, "marking", marking);
    if (assertions != null) Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    return ContextJson.project(
        ctx.postResult(
            "access/describe-requirements",
            body,
            value -> WireJson.fromTree(value, AccessRequirementsDescription.class)),
        ContextAccessRequirementsResult::new);
  }

  /**
   * Describe every rule in the environment's access policy, in declared order.
   *
   * @return all qualified access rule descriptions
   */
  public List<AccessRuleDescription> rules() {
    return ctx.accessPolicy().rules();
  }

  /**
   * Return the access policy document's own overall marking, as the document writes it. It is
   * display text: nothing in the client or the server interprets it. It comes from the same
   * response as {@link #rules()}, so reading both takes one request.
   *
   * @return the policy's marking, or {@code null} when the policy declares none
   */
  public String marking() {
    return ctx.accessPolicy().marking();
  }

  /**
   * Return the ids of every rule in the environment's access policy.
   *
   * <p>This derives the ids from {@link #rules()} so the SDK does not invent a second projection
   * endpoint.
   *
   * @return access rule ids in declared order
   */
  public List<String> ruleIds() {
    return rules().stream().map(rule -> rule.rule().ruleId()).toList();
  }
}
