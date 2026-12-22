package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.Assertion;
import com.ezclassify.rest.contract.CategoryView;
import com.ezclassify.rest.contract.CheckCoverageResult;
import com.ezclassify.rest.contract.ConceptDescription;
import com.ezclassify.rest.contract.ConceptNoticeType;
import com.ezclassify.rest.contract.ConceptView;
import com.ezclassify.rest.contract.ContextSchemeAggregateResult;
import com.ezclassify.rest.contract.ContextSchemeConceptDescriptionResult;
import com.ezclassify.rest.contract.ContextSchemeCoverageResult;
import com.ezclassify.rest.contract.ContextSchemeDiffResult;
import com.ezclassify.rest.contract.ContextSchemeExplainResult;
import com.ezclassify.rest.contract.ContextSchemeNoticesResult;
import com.ezclassify.rest.contract.ContextSchemeProcessResult;
import com.ezclassify.rest.contract.ContextSchemeRenderResult;
import com.ezclassify.rest.contract.ContextSchemeScanResult;
import com.ezclassify.rest.contract.ContextSchemeSuggestForCategoriesResult;
import com.ezclassify.rest.contract.ContextSchemeSuggestResult;
import com.ezclassify.rest.contract.ContextSchemeValidateResult;
import com.ezclassify.rest.contract.ContextSchemeViewResult;
import com.ezclassify.rest.contract.DiffResult;
import com.ezclassify.rest.contract.FormatView;
import com.ezclassify.rest.contract.LabelPresetView;
import com.ezclassify.rest.contract.MarkingDocument;
import com.ezclassify.rest.contract.MarkingInput;
import com.ezclassify.rest.contract.Notice;
import com.ezclassify.rest.contract.ProcessResult;
import com.ezclassify.rest.contract.ProcessingRole;
import com.ezclassify.rest.contract.RenderPreservation;
import com.ezclassify.rest.contract.RenderResult;
import com.ezclassify.rest.contract.ScanOutcome;
import com.ezclassify.rest.contract.SchemeScope;
import com.ezclassify.rest.contract.SchemeStructuralView;
import com.ezclassify.rest.contract.SchemeSummary;
import com.ezclassify.rest.contract.SuggestResult;
import com.ezclassify.rest.contract.ValidateResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scheme-domain operations bound to one scheme of an {@link EzClassifyContext}. Every call routes
 * through {@code /v1/ctx/{ctxId}/{version}/scheme/*}; the path selects the Context, so request
 * bodies carry payload only.
 *
 * <h2 id="views">One view per scheme</h2>
 *
 * <p>A Context can hold more than one scheme, such as the source and target of a crosswalk. {@link
 * EzClassifyContext#scheme()} is the view of the primary scheme and sends no selector. {@link
 * EzClassifyContext#schemes()} reaches any other scheme the Context holds by its Context-local key,
 * and that view sends the key as the {@code scheme} query parameter on every operation and read.
 * The operations themselves take no selector: the view picks the scheme. A key the Context does not
 * hold is refused by the server with a 404 on the first call; it never falls back to the primary
 * scheme. Answers are cached per view, so the same request on two views is two answers.
 *
 * <h2 id="reading-and-writing">Reading a marking and writing one</h2>
 *
 * <p>Two operations answer about one marking, and they are split by who is asking. {@link
 * #validate(String)} is the reader's call: code that displays a marking, gates on it, stores it, or
 * hands its facts to an access check calls it. {@link #process(String)} is the author's call: it
 * answers everything validate does, settled the same way, plus what someone writing the marking
 * needs, which is the corrections to the text, the fix paths the server has proven, the outputs the
 * request names and the picker options it asks for. On both, {@code valid} means the marking stands
 * once the server has settled it and {@code inputWasValid} means it was right as written. {@link
 * #explain(String)} takes what process takes and returns the step-by-step trace instead.
 *
 * <h2 id="resources">Reading the scheme itself</h2>
 *
 * <p>{@link #summary()}, {@link #concepts()}, {@link #categories()}, {@link #formats()}, {@link
 * #scopes()} and {@link #labelPresets()} read what the view's scheme declares rather than operate
 * on a marking. Each answers the bare resource, with no result envelope. Each reaches the server
 * the first time it is read and is then held as connection state, so a repeat costs no request,
 * {@link EzClassifyContext#clearCache()} leaves it in place and it never expires. It is read again
 * only after an answer reports that the Context's composition has moved. A resource is read at a
 * concrete version: the binding's own, or under {@code latest} or a version the server chooses, the
 * one the Context description names. A crosswalk's source and target are read through their own
 * views.
 *
 * <h2 id="formats">Formats and outputs</h2>
 *
 * <p>An {@code inputFormat} names what the input is read as; {@code null} lets recognition work it
 * out. For a scheme that declares surfaces it may name a view, by view id or by {@code
 * surface/view} address, or one of that view's forms. Either way {@code recognition.inputFormat}
 * reports the view the text was read as, never the form it happened to be read in.
 *
 * <p>An {@code outputFormat} names the output a result is written in. It selects output only and
 * never narrows what may be read. A scheme without surfaces names its outputs by format id and
 * writes its default format when none is named. A scheme with surfaces names them by {@code
 * surface/view} address, and when none is named writes each surface in its default for the
 * marking's role, or alone the one default that writes every other surface's scope beside its own.
 * A named output is written alone. The role is the request's role when it gives one, otherwise the
 * role recognition decides and reports in {@code recognition.role}. A part and a whole can
 * therefore come back in different views.
 *
 * <p>Set {@code scope} to judge one scheme scope. Omit it to judge the complete marking for its
 * role.
 */
public final class ContextScheme {

  private final EzClassifyContext ctx;

  /** The Context-local key this view sends, or null for the primary. */
  private final String selector;

  ContextScheme(EzClassifyContext ctx, String selector) {
    this.ctx = ctx;
    this.selector = selector;
  }

  /**
   * Process a marking for someone who is writing it: the author's call.
   *
   * <p>The answer is everything {@link #validate(String)} answers, settled the same way, plus the
   * corrections that turn the text into canonical text, what was read before repair, and the fix
   * paths the server has proven. Code that only reads a marking calls {@link #validate(String)};
   * the trace of how the server got its answer is {@link #explain(String)}.
   *
   * @param marking the marking text, as typed
   * @return the settled facts, {@code valid} and {@code inputWasValid}, the errors, corrections and
   *     proven fix paths, and the marking written back in {@code rendered}
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeProcessResult process(String marking) {
    return process(marking, ProcessOptions.defaults());
  }

  /**
   * Process a marking with every option the operation takes. Each option is sent under its wire
   * name only when set; {@code null} leaves it off the request.
   *
   * <p>A composer sends what was typed in {@code marking} and the facts already chosen in {@code
   * assertions}, often on every keystroke, and the server settles the two together as one marking.
   * Either may be empty: an empty {@code marking} with assertions processes the chosen facts alone.
   * Naming the outputs a host binds its fields to in {@code outputs}, and the categories whose
   * pickers it shows in {@code suggestFor}, gets the reading, every rendering and every picker's
   * options from one call. Nothing beyond what is named is written: {@code renders} is empty unless
   * outputs are named, and {@code suggestionsFor} is absent unless categories are.
   *
   * @param marking the marking text, as typed; empty when {@code assertions} carries the marking
   * @param options immutable operation choices
   * @return the settled facts, {@code valid} and {@code inputWasValid}, the errors, corrections and
   *     proven fix paths, the marking written back in {@code rendered}, a rendering for each output
   *     named, and the options for each category named
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeProcessResult process(String marking, ProcessOptions options) {
    Args.required(options, "options");
    String inputFormat = options.inputFormat();
    String outputFormat = options.outputFormat();
    String scope = options.scope();
    List<Assertion> assertions = options.assertions();
    ProcessingRole role = options.role();
    MarkingDocument document = options.document();
    List<String> outputs = options.outputs();
    List<String> suggestFor = options.suggestFor();
    List<String> conditions = options.evaluateConditions();

    Args.required(marking, "marking");
    JsonObject body = new JsonObject();
    Json.put(body, "marking", marking);
    option(body, "inputFormat", inputFormat);
    option(body, "outputFormat", outputFormat);
    option(body, "scope", scope);
    if (assertions != null) Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    if (role != null) Json.put(body, "role", role.toWire());
    if (document != null) Json.put(body, "document", WireJson.toTree(document));
    if (outputs != null) Json.put(body, "outputs", Json.stringArray(outputs));
    if (conditions != null) Json.put(body, "evaluateConditions", Json.stringArray(conditions));
    if (suggestFor != null) Json.put(body, "suggestFor", Json.stringArray(suggestFor));
    return ContextJson.project(
        ctx.postResult(
            at("scheme/process"), body, value -> WireJson.fromTree(value, ProcessResult.class)),
        ContextSchemeProcessResult::new);
  }

  /**
   * Judge a marking for someone who is reading it: the reader's call.
   *
   * <p>Code that displays a marking, gates on it, stores it, or hands its facts to an access check
   * or a rollup calls this. The server settles the input exactly as {@link #process(String)} does
   * and then judges it, so {@code valid} and {@code inputWasValid} mean the same here as on every
   * other operation. Fix paths and corrections to the text are an author's concern and come from
   * {@link #process(String)}.
   *
   * @param marking the marking text
   * @return the settled facts, the verdicts, errors and warnings, the changes settling made, the
   *     marking written back with its assessment, how recognition read it, the notices and the
   *     display color
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeValidateResult validate(String marking) {
    return validate(marking, ValidateOptions.defaults());
  }

  /**
   * Judge a marking given as text, with every option the operation takes. Each option is sent under
   * its wire name only when set; {@code null} leaves it off the request.
   *
   * @param marking the marking text
   * @param options immutable operation choices
   * @return the settled facts, the verdicts, errors and warnings, the changes settling made, the
   *     marking written back with its assessment, how recognition read it, the notices and the
   *     display color
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeValidateResult validate(String marking, ValidateOptions options) {
    Args.required(options, "options");
    String inputFormat = options.inputFormat();
    String outputFormat = options.outputFormat();
    String scope = options.scope();
    ProcessingRole role = options.role();
    MarkingDocument document = options.document();

    Args.required(marking, "marking");
    JsonObject body = new JsonObject();
    Json.put(body, "marking", marking);
    option(body, "inputFormat", inputFormat);
    return validate(body, outputFormat, scope, role, document);
  }

  /**
   * Judge a marking given as facts: the reader's call for a marking that a document or an author
   * states as facts rather than text.
   *
   * <p>Pass facts only as they were stated, before any engine settled them. The {@code assertions}
   * of an earlier result are settled already, and validating them can call a marking valid whose
   * text was not.
   *
   * @param assertions the marking as facts as stated
   * @return the settled facts, the verdicts, errors and warnings, the changes settling made, the
   *     marking written back with its assessment, the notices and the display color
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeValidateResult validate(List<Assertion> assertions) {
    return validate(assertions, FactsValidateOptions.defaults());
  }

  /**
   * Judge a marking given as facts, with every option the operation takes. Each option is sent
   * under its wire name only when set; {@code null} leaves it off the request. There is no input
   * format: facts carry no text to read.
   *
   * @param assertions the marking as facts as stated, never the settled assertions of an earlier
   *     result
   * @param options immutable operation choices
   * @return the settled facts, the verdicts, errors and warnings, the changes settling made, the
   *     marking written back with its assessment, the notices and the display color
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeValidateResult validate(
      List<Assertion> assertions, FactsValidateOptions options) {
    Args.required(options, "options");
    String outputFormat = options.outputFormat();
    String scope = options.scope();
    ProcessingRole role = options.role();
    MarkingDocument document = options.document();

    Args.requiredList(assertions, "assertions");
    // The route takes the marking in exactly one of {@code marking} and `assertions` and refuses a
    // body
    // with both, so facts go out with no {@code marking} beside them.
    JsonObject body = new JsonObject();
    Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    return validate(body, outputFormat, scope, role, document);
  }

  private ContextSchemeValidateResult validate(
      JsonObject body,
      String outputFormat,
      String scope,
      ProcessingRole role,
      MarkingDocument document) {
    option(body, "outputFormat", outputFormat);
    option(body, "scope", scope);
    if (role != null) Json.put(body, "role", role.toWire());
    if (document != null) Json.put(body, "document", WireJson.toTree(document));
    return ContextJson.project(
        ctx.postResult(
            at("scheme/validate"), body, value -> WireJson.fromTree(value, ValidateResult.class)),
        ContextSchemeValidateResult::new);
  }

  /**
   * Explain, step by step, how the server settles a marking.
   *
   * <p>Takes what {@link #process(String)} takes, apart from the outputs and picker categories that
   * only add to a process result, and returns the trace of that same processing: what was read,
   * repaired, inferred and found wrong, and what was written. Reach for it when someone wants to
   * know why a marking came out the way it did. No other operation returns the trace.
   *
   * @param marking the marking text, as typed
   * @return the trace: each step, the repairs and inferences, the validation issues, the final
   *     assertions, and the marking as written
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeExplainResult explain(String marking) {
    return explain(marking, ExplainOptions.defaults());
  }

  /**
   * Explain how the server settles a marking, with every option the operation takes. Each option is
   * sent under its wire name only when set; {@code null} leaves it off the request.
   *
   * @param marking the marking text, as typed; empty when {@code assertions} carries the marking
   * @param options immutable operation choices
   * @return the trace: each step, the repairs and inferences, the validation issues, the final
   *     assertions, and the marking as written
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeExplainResult explain(String marking, ExplainOptions options) {
    Args.required(options, "options");
    String inputFormat = options.inputFormat();
    String outputFormat = options.outputFormat();
    String scope = options.scope();
    List<Assertion> assertions = options.assertions();
    ProcessingRole role = options.role();
    MarkingDocument document = options.document();

    Args.required(marking, "marking");
    JsonObject body = new JsonObject();
    Json.put(body, "marking", marking);
    option(body, "inputFormat", inputFormat);
    option(body, "outputFormat", outputFormat);
    option(body, "scope", scope);
    if (assertions != null) Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    if (role != null) Json.put(body, "role", role.toWire());
    if (document != null) Json.put(body, "document", WireJson.toTree(document));
    return ContextJson.project(
        ctx.postResult(
            at("scheme/explain"),
            body,
            value -> ContextJson.explanationTrace(value.getAsJsonObject())),
        ContextSchemeExplainResult::new);
  }

  /**
   * Picker options for a partial marking.
   *
   * @param marking the text typed so far; an empty string requests the opening choices
   * @return the concepts a picker may offer, and any advisories raised while building them. How the
   *     marking reads and whether it stands are what {@link #validate(String)} and {@link
   *     #process(String)} answer
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeSuggestResult suggest(String marking) {
    return suggest(marking, SuggestOptions.defaults());
  }

  /**
   * Picker options with every option the operation takes. Each option is sent under its wire name
   * only when set; {@code null} leaves it off the request, and {@code false} is sent.
   *
   * @param marking the text typed so far; an empty string requests the opening choices
   * @param options immutable operation choices
   * @return the concepts a picker may offer, and any advisories raised while building them
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeSuggestResult suggest(String marking, SuggestOptions options) {
    Args.required(options, "options");
    String inputFormat = options.inputFormat();
    String outputFormat = options.outputFormat();
    String scope = options.scope();
    String filter = options.filter();
    Boolean includeGated = options.includeGated();

    Args.required(marking, "marking");
    JsonObject body = new JsonObject();
    Json.put(body, "marking", marking);
    option(body, "inputFormat", inputFormat);
    option(body, "outputFormat", outputFormat);
    option(body, "scope", scope);
    option(body, "filter", filter);
    if (includeGated != null) body.addProperty("includeGated", includeGated);
    return ContextJson.project(
        ctx.postResult(at("scheme/suggest"), body, value -> suggestResult(value, "suggest")),
        ContextSchemeSuggestResult::new);
  }

  /**
   * Request picker alternatives for facts, with no text input beside them.
   *
   * @param assertions the complete committed facts
   * @return the available choices and advisories
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeSuggestResult suggest(List<Assertion> assertions) {
    return suggest(assertions, FactsSuggestOptions.defaults());
  }

  /**
   * Request picker alternatives for facts using immutable presentation choices.
   *
   * @param assertions the complete committed facts
   * @param options immutable choices with no text input format
   * @return the available choices and advisories
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeSuggestResult suggest(
      List<Assertion> assertions, FactsSuggestOptions options) {
    Args.requiredList(assertions, "assertions");
    Args.required(options, "options");
    JsonObject body = new JsonObject();
    Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    option(body, "outputFormat", options.outputFormat());
    option(body, "scope", options.scope());
    option(body, "filter", options.filter());
    if (options.includeGated() != null) body.addProperty("includeGated", options.includeGated());
    return ContextJson.project(
        ctx.postResult(at("scheme/suggest"), body, value -> suggestResult(value, "suggest")),
        ContextSchemeSuggestResult::new);
  }

  /**
   * Picker options for several categories against one committed assertion set, in one round trip.
   *
   * <p>Each category is answered as if that category's own assertions were absent, so a picker
   * shows the alternatives to the current selection rather than only what is still addable beside
   * it. An author who is processing the marking anyway gets the same map from that call by naming
   * the categories in its {@code suggestFor}.
   *
   * @param assertions the caller's complete committed assertion set
   * @param categoryIds category ids to produce suggestions for
   * @return the options keyed by category id, one entry for each requested category
   * @throws IllegalArgumentException if a required argument is null
   * @throws EzClassifyClientException if the server rejects the call, or answers without a result
   *     for every requested category
   */
  public ContextSchemeSuggestForCategoriesResult suggestForCategories(
      List<Assertion> assertions, List<String> categoryIds) {
    return suggestForCategories(assertions, categoryIds, null, null);
  }

  /**
   * Picker options for several categories, choosing the output previews are written in and the
   * suggestion scope. Each option is sent under its wire name only when set. There is no input
   * format: the committed state is already facts, never text.
   *
   * @param assertions the caller's complete committed assertion set
   * @param categoryIds category ids to produce suggestions for
   * @param outputFormat the output suggestion previews are written in, or {@code null} for the
   *     default (see <a href="#formats">Formats and outputs</a>)
   * @param scope the suggestion scope, named with one of the scheme's scope ids, restricting
   *     suggestions to the concepts and categories that scope owns; {@code null} for the whole
   *     marking
   * @return the options keyed by category id, one entry for each requested category
   * @throws IllegalArgumentException if a required argument is null
   * @throws EzClassifyClientException if the server rejects the call, or answers without a result
   *     for every requested category
   */
  public ContextSchemeSuggestForCategoriesResult suggestForCategories(
      List<Assertion> assertions, List<String> categoryIds, String outputFormat, String scope) {
    Args.requiredList(assertions, "assertions");
    Args.requiredList(categoryIds, "categoryIds");
    JsonObject body = new JsonObject();
    Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    Json.put(body, "categoryIds", Json.stringArray(categoryIds));
    option(body, "outputFormat", outputFormat);
    option(body, "scope", scope);
    // The answer is the map itself, so naming no category legitimately comes back as an empty
    // object; the check below, not the envelope, decides whether the answer is whole.
    return ContextJson.project(
        ctx.postResult(
            at("scheme/suggest-for-categories"),
            body,
            value -> suggestionsByCategory(value, categoryIds),
            EzClassifyContext.EmptyResult.ALLOWED),
        ContextSchemeSuggestForCategoriesResult::new);
  }

  /**
   * Check the suggest-for-categories answer and key it by category id, in the order the server sent
   * it. A caller looks a category up by an id it already holds, so a partial answer would reveal as
   * a {@code null} far from the call that caused it. This runs inside the cached call, so a
   * malformed answer is never kept for the next caller.
   */
  private static Map<String, SuggestResult> suggestionsByCategory(
      JsonElement value, List<String> categoryIds) {
    if (!value.isJsonObject()) {
      throw new MalformedResponseException(
          "Context suggest-for-categories response is not a map of results keyed by category id");
    }
    Map<String, SuggestResult> byCategory = new LinkedHashMap<>();
    for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
      if (!entry.getValue().isJsonObject()) {
        throw new MalformedResponseException(
            "Context suggest-for-categories response carries no result for category "
                + entry.getKey());
      }
      byCategory.put(entry.getKey(), suggestResult(entry.getValue(), "suggest-for-categories"));
    }
    List<String> missing =
        categoryIds.stream().filter(id -> !byCategory.containsKey(id)).distinct().toList();
    if (!missing.isEmpty()) {
      throw new MalformedResponseException(
          "Context suggest-for-categories response answered no result for: "
              + String.join(", ", missing));
    }
    return Collections.unmodifiableMap(byCategory);
  }

  /**
   * Decode one suggestion result. Suggest, each suggest-for-categories entry and each entry of a
   * process result's {@code suggestionsFor} all decode through {@link WireJson}, so one wire shape
   * has one reader.
   */
  private static SuggestResult suggestResult(JsonElement value, String operation) {
    if (!value.isJsonObject()) {
      throw new MalformedResponseException(
          "Context " + operation + " result is not a suggestion result object");
    }
    return WireJson.fromTree(value, SuggestResult.class);
  }

  /**
   * Aggregate multiple markings into a single rolled-up marking.
   *
   * @param markings the markings to combine, all wholes unless the role is part
   * @return the rolled-up whole marking, with the aggregated assertions and rendering
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeAggregateResult aggregate(List<String> markings) {
    return aggregate(markings, AggregateOptions.defaults());
  }

  /**
   * Aggregate multiple markings with every option the operation takes. Each option is sent under
   * its wire name only when set.
   *
   * @param markings the markings to combine, all wholes unless the role is part
   * @param options immutable operation choices
   * @return the rolled-up whole marking, with the aggregated assertions and rendering
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeAggregateResult aggregate(List<String> markings, AggregateOptions options) {
    Args.required(options, "options");
    String inputFormat = options.inputFormat();
    String outputFormat = options.outputFormat();
    String scope = options.scope();
    ProcessingRole role = options.role();
    MarkingInput whole = options.whole();

    Args.requiredList(markings, "markings");
    JsonObject body = new JsonObject();
    Json.put(body, "markings", Json.stringArray(markings));
    option(body, "inputFormat", inputFormat);
    option(body, "outputFormat", outputFormat);
    option(body, "scope", scope);
    if (role != null) Json.put(body, "role", role.toWire());
    if (whole != null) Json.put(body, "document", WireJson.toTree(Map.of("whole", whole)));
    return ContextJson.project(
        ctx.postResult(
            at("scheme/aggregate"),
            body,
            value -> ContextJson.aggregateResult(value.getAsJsonObject())),
        ContextSchemeAggregateResult::new);
  }

  /**
   * Aggregate already-parsed assertion sets into a single rolled-up marking.
   *
   * <p>The counterpart to {@link #aggregate(List)} for callers that already hold parsed assertions.
   * Each inner list is one marking's assertions; the request carries them in the {@code
   * assertionSets} body field (mutually exclusive with {@code markings}), skipping the server's
   * string-parse stage while the rest of the aggregate pipeline runs identically. Transports
   * marking state losslessly: scope-only assertions and capture values survive the round trip.
   *
   * @param assertionSets the assertion sets to combine, one inner list per marking
   * @return the rolled-up whole marking, with the aggregated assertions and rendering
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeAggregateResult aggregateAssertions(List<List<Assertion>> assertionSets) {
    return aggregateAssertions(assertionSets, FactsAggregateOptions.defaults());
  }

  /**
   * Aggregate already-parsed assertion sets with every option the operation takes. Each option is
   * sent under its wire name only when set. There is no input format: nothing is parsed.
   *
   * @param assertionSets the assertion sets to combine, one inner list per marking
   * @param options immutable operation choices
   * @return the rolled-up whole marking, with the aggregated assertions and rendering
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeAggregateResult aggregateAssertions(
      List<List<Assertion>> assertionSets, FactsAggregateOptions options) {
    Args.required(options, "options");
    String outputFormat = options.outputFormat();
    String scope = options.scope();
    ProcessingRole role = options.role();
    MarkingInput whole = options.whole();

    Args.requiredList(assertionSets, "assertionSets");
    JsonObject body = new JsonObject();
    Json.put(body, "assertionSets", ContextJson.assertionSetArray(assertionSets));
    option(body, "outputFormat", outputFormat);
    option(body, "scope", scope);
    if (role != null) Json.put(body, "role", role.toWire());
    if (whole != null) Json.put(body, "document", WireJson.toTree(Map.of("whole", whole)));
    return ContextJson.project(
        ctx.postResult(
            at("scheme/aggregate"),
            body,
            value -> ContextJson.aggregateResult(value.getAsJsonObject())),
        ContextSchemeAggregateResult::new);
  }

  /**
   * Scan free text for markings recognized by this view's scheme.
   *
   * @param text the free text to scan
   * @return the markings found, each with its position in the source text and what validate answers
   *     for it, read in the role it was found in, the spans no part marking governs where the
   *     scheme requires one, and how far the scan got. A scan reads a document and does not author
   *     it, so a hit carries no fix paths; process one region to correct it. An empty result list
   *     is what a clean document and an abandoned scan both look like, so callers that act on the
   *     answer read the limits.
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeScanResult scan(String text) {
    return scan(text, ScanOptions.defaults());
  }

  /**
   * Scan free text for markings with every option the operation takes. Each option is sent under
   * its wire name only when set; {@code null} leaves it off the request.
   *
   * @param text the free text to scan
   * @param options immutable operation choices
   * @return the markings found, each with what validate answers for it, the unmarked spans, and how
   *     far the scan got
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeScanResult scan(String text, ScanOptions options) {
    Args.required(options, "options");
    String inputFormat = options.inputFormat();
    String outputFormat = options.outputFormat();
    Args.required(text, "text");
    JsonObject body = new JsonObject();
    Json.put(body, "text", text);
    option(body, "inputFormat", inputFormat);
    option(body, "outputFormat", outputFormat);
    if (options.document() != null) Json.put(body, "document", WireJson.toTree(options.document()));
    return ContextJson.project(
        ctx.postResult(
            at("scheme/scan"), body, value -> WireJson.fromTree(value, ScanOutcome.class)),
        ContextSchemeScanResult::new);
  }

  /**
   * Render assertions into a marking string in the scheme's default format.
   *
   * @param assertions the assertions to render
   * @return the rendered marking string in the scheme's default format
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeRenderResult render(List<Assertion> assertions) {
    return render(assertions, RenderOptions.defaults());
  }

  /**
   * Render assertions in a named output with an explicit preservation requirement.
   *
   * @param assertions the assertions to render
   * @param options immutable operation choices
   * @return the rendered marking and its preservation assessment
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeRenderResult render(List<Assertion> assertions, RenderOptions options) {
    Args.required(options, "options");
    String outputFormat = options.outputFormat();
    RenderPreservation preservation = options.preservation();

    Args.requiredList(assertions, "assertions");
    JsonObject body = new JsonObject();
    Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    option(body, "outputFormat", outputFormat);
    if (preservation != null) Json.put(body, "preservation", preservation.toWire());
    return ContextJson.project(
        ctx.postResult(
            at("scheme/render"), body, value -> WireJson.fromTree(value, RenderResult.class)),
        ContextSchemeRenderResult::new);
  }

  /**
   * Report whether a set of part markings is covered by a whole marking.
   *
   * @param whole the marking of the whole
   * @param parts the markings it must cover
   * @return the coverage report describing whether and how the whole covers the parts
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeCoverageResult checkCoverage(String whole, List<String> parts) {
    return checkCoverage(whole, parts, null, null);
  }

  /**
   * Report whether part markings are covered by a whole marking, choosing what the markings are
   * read as and the output markings in the report are written in. Each option is sent under its
   * wire name only when set.
   *
   * @param whole the marking of the whole
   * @param parts the markings it must cover
   * @param inputFormat what the whole and part markings are read as, or {@code null} to let
   *     recognition work it out (see <a href="#formats">Formats and outputs</a>)
   * @param outputFormat the output markings in the report are written in, or {@code null} for the
   *     default (see <a href="#formats">Formats and outputs</a>)
   * @return the coverage report describing whether and how the whole covers the parts
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeCoverageResult checkCoverage(
      String whole, List<String> parts, String inputFormat, String outputFormat) {
    Args.requiredList(parts, "parts");
    Args.required(whole, "whole");
    JsonObject body = new JsonObject();
    Json.put(body, "parts", Json.stringArray(parts));
    Json.put(body, "whole", whole);
    option(body, "inputFormat", inputFormat);
    option(body, "outputFormat", outputFormat);
    return ContextJson.project(
        ctx.postResult(
            at("scheme/check-coverage"),
            body,
            value -> WireJson.fromTree(value, CheckCoverageResult.class)),
        ContextSchemeCoverageResult::new);
  }

  /**
   * Describe a concept's definition, guidance, and applicable rules.
   *
   * @param conceptId the id of the concept to describe
   * @param categoryId the id of the category the concept belongs to
   * @return the concept description, with its display name, definition, guidance, and applicable
   *     rules
   * @throws IllegalArgumentException if a required argument is null or empty
   */
  public ContextSchemeConceptDescriptionResult describeConcept(
      String conceptId, String categoryId) {
    return describeConcept(conceptId, categoryId, null);
  }

  /**
   * Describe a concept. {@code view} optionally selects the concept property used for the display
   * name; pass {@code null} for the default.
   *
   * @param conceptId the id of the concept to describe
   * @param categoryId the id of the category the concept belongs to
   * @param view the view that selects the display name, or {@code null} for the default
   * @return the concept description, with its display name, definition, guidance, and applicable
   *     rules
   * @throws IllegalArgumentException if {@code conceptId} or {@code categoryId} is empty
   */
  public ContextSchemeConceptDescriptionResult describeConcept(
      String conceptId, String categoryId, String view) {
    StringBuilder q =
        new StringBuilder("scheme/describe-concept?conceptId=")
            .append(requiredParam(conceptId, "conceptId"))
            .append("&categoryId=")
            .append(requiredParam(categoryId, "categoryId"));
    if (view != null && !view.isEmpty()) q.append("&view=").append(enc(view));
    return ContextJson.project(
        ctx.getResult(at(q.toString()), value -> conceptDescription(value.getAsJsonObject())),
        ContextSchemeConceptDescriptionResult::new);
  }

  private static ConceptDescription conceptDescription(JsonObject o) {
    return new ConceptDescription(
        Json.optString(o, "conceptId"),
        Json.optString(o, "categoryId"),
        Json.optString(o, "name"),
        Json.nullableString(o, "marking"),
        Json.nullableString(o, "viewsMarking"),
        Json.nullableString(o, "membersMarking"),
        Json.isNull(o, "definition") ? null : Json.optString(o, "definition"),
        Json.isNull(o, "guidance") ? null : Json.optString(o, "guidance"),
        o.has("rules") ? ContextJson.stringList(Json.optArray(o, "rules")) : null,
        ContextJson.stringList(Json.optArray(o, "lines")));
  }

  /**
   * Diff two marking strings into added / removed / common assertions.
   *
   * @param a the baseline marking
   * @param b the marking to compare against the baseline
   * @return the diff, grouping assertions into added, removed, and common
   */
  public ContextSchemeDiffResult diff(String a, String b) {
    return diff(a, b, null);
  }

  /**
   * Diff two marking strings, naming what both are read as. There is no output format: the result
   * is assertions, not a rendered string.
   *
   * @param a the baseline marking
   * @param b the marking to compare against the baseline
   * @param inputFormat what both markings are read as, or {@code null} to let recognition work it
   *     out (see <a href="#formats">Formats and outputs</a>)
   * @return the diff, grouping assertions into added, removed, and common
   */
  public ContextSchemeDiffResult diff(String a, String b, String inputFormat) {
    JsonObject body = new JsonObject();
    Json.put(body, "a", a);
    Json.put(body, "b", b);
    option(body, "inputFormat", inputFormat);
    return ContextJson.project(
        ctx.postResult(at("scheme/diff"), body, value -> diffResult(value.getAsJsonObject())),
        ContextSchemeDiffResult::new);
  }

  private static DiffResult diffResult(JsonObject o) {
    return new DiffResult(
        ContextJson.assertions(Json.optArray(o, "added")),
        ContextJson.assertions(Json.optArray(o, "removed")),
        ContextJson.assertions(Json.optArray(o, "common")));
  }

  /**
   * Collect the concept notices for a set of assertions.
   *
   * <p>Call this when you hold assertions that did not come from a result of this client, for
   * example a set assembled from a picker. Process, validate, aggregate, and every other rich
   * result already carry their own notices in the {@code notices} field, so reading the notices for
   * a marking you just processed takes no second round trip.
   *
   * @param assertions the assertions to gather notices for
   * @return the notices that apply to the supplied assertions
   * @throws IllegalArgumentException if a required argument is null
   */
  public ContextSchemeNoticesResult notices(List<Assertion> assertions) {
    Args.requiredList(assertions, "assertions");
    JsonObject body = new JsonObject();
    Json.put(body, "assertions", ContextJson.assertionArray(assertions));
    return ContextJson.project(
        ctx.postResult(at("scheme/notices"), body, value -> notices(value.getAsJsonArray())),
        ContextSchemeNoticesResult::new);
  }

  private static List<Notice> notices(JsonArray arr) {
    List<Notice> out = new java.util.ArrayList<>(arr.size());
    for (int i = 0; i < arr.size(); i++) {
      JsonObject n = arr.get(i).getAsJsonObject();
      out.add(
          new Notice(
              Json.optString(n, "conceptId"),
              Json.optString(n, "conceptName"),
              ConceptNoticeType.fromString(Json.requiredString(n, "type")),
              Json.optString(n, "text"),
              Json.requiredBoolean(n, "required"),
              ContextJson.stringMap(Json.optObject(n, "views"))));
    }
    return List.copyOf(out);
  }

  /**
   * Build a render-ready structural view of this view's scheme.
   *
   * <p>The view is a cached operation: a repeat costs no request, within five minutes on an
   * unpinned binding and for as long as the composition holds under a concrete version.
   *
   * @return the structural view, with the scheme's concepts grouped by category
   */
  public ContextSchemeViewResult view() {
    return ContextJson.project(
        ctx.getResult(
            at("scheme/view"), value -> WireJson.fromTree(value, SchemeStructuralView.class)),
        ContextSchemeViewResult::new);
  }

  /**
   * Read the metadata of this view's scheme.
   *
   * <p>The summary is the scheme's identity and presentation: id, version, name, description, the
   * default scope and render formats, the display vocabulary and color rules. It answers the bare
   * resource with no result envelope, and is held after the first read (see <a
   * href="#resources">Reading the scheme itself</a>).
   *
   * @return the scheme summary
   * @throws EzClassifyClientException if the server rejects the request, including a 404 for a
   *     selector the Context does not hold and a 429 that carries {@link
   *     EzClassifyClientException#retryAfter()}, or answers a malformed body
   */
  public SchemeSummary summary() {
    return ctx.getResource(at("scheme"), SchemeSummary.class);
  }

  /**
   * List every concept of this view's scheme.
   *
   * @return the concepts as concept views: id, name, views, categories, parents, position, rank and
   *     display metadata
   * @throws EzClassifyClientException if the server rejects the request, including a 404 for a
   *     selector the Context does not hold, or returns a non-array response
   */
  public List<ConceptView> concepts() {
    return ctx.getResourceList(at("scheme/concepts"), ConceptView.class);
  }

  /**
   * List every category of this view's scheme, in declared order.
   *
   * @return the categories as category views: label, scopes, rollup, default concept and concept
   *     sort order
   * @throws EzClassifyClientException if the server rejects the request, including a 404 for a
   *     selector the Context does not hold, or returns a non-array response
   */
  public List<CategoryView> categories() {
    return ctx.getResourceList(at("scheme/categories"), CategoryView.class);
  }

  /**
   * List the formats this view's scheme writes.
   *
   * @return one format view per format: its id, the surface it writes, its resolved layout and how
   *     its text is framed. The field trees stay server-side.
   * @throws EzClassifyClientException if the server rejects the request, including a 404 for a
   *     selector the Context does not hold, or returns a non-array response
   */
  public List<FormatView> formats() {
    return ctx.getResourceList(at("scheme/formats"), FormatView.class);
  }

  /**
   * List the scopes this view's scheme declares, in declaration order.
   *
   * @return the scope definitions in the order a selector offers them; empty, never {@code null},
   *     when the scheme declares none
   * @throws EzClassifyClientException if the server rejects the request, including a 404 for a
   *     selector the Context does not hold, or returns a non-array response
   */
  public List<SchemeScope> scopes() {
    return ctx.getResourceList(at("scheme/scopes"), SchemeScope.class);
  }

  /**
   * List the label presets of this view's scheme.
   *
   * <p>A preset is listed by name and scope only: the marking it stands for stays server-side, and
   * {@link #applyPreset(String)} on the same view is the only way to expand one.
   *
   * @return one preset view per preset: id, label, description and scope; empty, never {@code
   *     null}, when the scheme declares none
   * @throws EzClassifyClientException if the server rejects the request, including a 404 for a
   *     selector the Context does not hold, or returns a non-array response
   */
  public List<LabelPresetView> labelPresets() {
    return ctx.getResourceList(at("scheme/label-presets"), LabelPresetView.class);
  }

  /**
   * Expand a label preset through this view's scheme, written in the scheme's default output.
   *
   * @param presetId the id of the preset to expand
   * @return what {@link #validate(String)} answers for the marking the preset stands for
   * @throws IllegalArgumentException if {@code presetId} is null or blank
   * @throws EzClassifyClientException if the server rejects the call, including a 404 when the
   *     scheme declares no preset by that id
   */
  public ContextSchemeValidateResult applyPreset(String presetId) {
    return applyPreset(presetId, null);
  }

  /**
   * Expand a label preset, choosing the output it is written in.
   *
   * <p>A preset's marking string stays server-side, so this is the only way to order one. A preset
   * is a stored marking, so there is nothing to correct and no fix path to offer: the answer is
   * what validate answers for the marking it stands for.
   *
   * @param presetId the id of the preset to expand
   * @param outputFormat the output to write: a format id, or for a scheme that declares surfaces,
   *     an output as that scheme defines it, such as a {@code surface/view} address; {@code null}
   *     for the scheme's default (see <a href="#formats">Formats and outputs</a>)
   * @return what {@link #validate(String)} answers for the marking the preset stands for
   * @throws IllegalArgumentException if {@code presetId} is null or blank
   * @throws EzClassifyClientException if the server rejects the call, including a 404 when the
   *     scheme declares no preset by that id
   */
  public ContextSchemeValidateResult applyPreset(String presetId, String outputFormat) {
    Args.requiredId(presetId, "presetId");
    JsonObject body = new JsonObject();
    Json.put(body, "presetId", presetId);
    option(body, "outputFormat", outputFormat);
    return ContextJson.project(
        ctx.postResult(
            at("scheme/apply-preset"),
            body,
            value -> WireJson.fromTree(value, ValidateResult.class)),
        ContextSchemeValidateResult::new);
  }

  /**
   * Set an optional body field under its wire name when the caller supplied a value. An empty
   * string counts as unset, so it never reaches the server as an unknown format or scope id.
   */
  private static void option(JsonObject body, String wireName, String value) {
    if (value != null && !value.isEmpty()) Json.put(body, wireName, value);
  }

  /**
   * The request path for a scheme route on this view: the route as is for the primary scheme,
   * otherwise the route with the one {@code scheme} query parameter every scheme route declares,
   * joined to any query the route already carries.
   */
  private String at(String route) {
    if (selector == null) return route;
    return route + (route.indexOf('?') < 0 ? '?' : '&') + "scheme=" + enc(selector);
  }

  /** Encode a required query-string identifier, refusing an empty one at the boundary. */
  private static String requiredParam(String value, String name) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return enc(value);
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }
}
