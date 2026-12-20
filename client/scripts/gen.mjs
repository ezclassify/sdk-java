#!/usr/bin/env node
/**
 * Generates Java records and sealed unions from the vendored OpenAPI document.
 *
 * Usage:
 *   node scripts/gen.mjs <output-dir> <java-package> <openapi.yaml>
 *   node scripts/gen.mjs --response-shapes <openapi.yaml> <output-dir> <java-package>
 *
 * Each record also declares a JSON_FIELD_* constant per field, holding the
 * field's wire name, for code that reads or writes the JSON form directly.
 *
 * The --response-shapes form writes one package-private table instead: the
 * members every success response must carry, which the client checks before
 * it reads or caches a body. It is not a wire type, so it is generated into the
 * client module that reads it rather than into the contract package.
 *
 * Build-time only, no runtime dependencies added.
 */

import fs from 'fs';
import path from 'path';
import { createRequire } from 'module';

// Code generation dependencies belong to the repository's existing tools
// package, not to the published types artifact. Resolve YAML from that pinned
// toolchain even though this script lives under client/.
const toolsRequire = createRequire(new URL('../../tools/package.json', import.meta.url));
const { parseDocument } = toolsRequire('yaml');

if (process.argv[2] === '--response-shapes') {
  const [shapesOpenapi, shapesDir, shapesPackage] = process.argv.slice(3);
  if (!shapesOpenapi || !shapesDir || !shapesPackage) {
    console.error('Usage: node scripts/gen.mjs --response-shapes <openapi.yaml> <output-dir> <java-package>');
    process.exit(1);
  }
  const contract = parseDocument(fs.readFileSync(shapesOpenapi, 'utf8')).toJS({ maxAliasCount: 0 });
  fs.rmSync(shapesDir, { recursive: true, force: true });
  fs.mkdirSync(shapesDir, { recursive: true });
  const target = path.join(shapesDir, 'ResponseShapes.java');
  fs.writeFileSync(target, responseShapesSource(contract, shapesPackage), 'utf8');
  console.log(`[gen] generated ${target}`);
  process.exit(0);
}

/**
 * The Java source of the response shape table: for every operation, the shape its JSON success
 * body must have, and for every component schema a success body can reach, the members it
 * requires and the containers it holds. Derived from the `required` lists and nothing else; no
 * schema or member is named by hand.
 */
function responseShapesSource(contract, javaPackage) {
  const schemas = contract.components?.schemas;
  if (!schemas) throw new Error('[gen] OpenAPI components.schemas is required');
  const operations = [];
  const reachable = new Set();
  const visit = (schema) => {
    if (!schema || typeof schema !== 'object') return;
    if (schema.$ref) {
      const name = componentName(schemas, schema.$ref);
      if (reachable.has(name)) return;
      reachable.add(name);
      visit(schemas[name]);
      return;
    }
    for (const property of Object.values(schema.properties ?? {})) visit(property);
    visit(schema.items);
    if (typeof schema.additionalProperties === 'object') visit(schema.additionalProperties);
    for (const alternative of [...(schema.anyOf ?? []), ...(schema.oneOf ?? []), ...(schema.allOf ?? [])]) {
      visit(alternative);
    }
  };
  for (const [route, item] of Object.entries(contract.paths ?? {})) {
    for (const [method, operation] of Object.entries(item)) {
      if (!['get', 'post', 'put', 'patch', 'delete'].includes(method)) continue;
      const successes = Object.entries(operation.responses ?? {}).filter(([code]) => /^2\d\d$/.test(code));
      for (const [code, response] of successes) {
        const body = response.content?.['application/json']?.schema;
        if (!body) continue;
        const key = `${method.toUpperCase()} ${route}`;
        if (successes.length > 1) throw new Error(`[gen] ${key} declares more than one JSON success response (${code})`);
        const shape = responseShape(schemas, body);
        if (shape === null) throw new Error(`[gen] the success response of ${key} has no checkable shape`);
        operations.push([key, shape]);
        visit(body);
      }
    }
  }
  if (operations.length === 0) throw new Error('[gen] the OpenAPI document declares no JSON success response');
  const components = [...reachable].sort().flatMap((name) => {
    const shape = responseShape(schemas, schemas[name]);
    return shape === null ? [] : [[name, shape]];
  });
  const contractPackage = javaPackage.replace(/\.client$/, '.contract');
  const unions = Object.entries(schemas).filter(([, schema]) => schema.discriminator).map(
    ([name, { discriminator: { propertyName, mapping } }]) => {
      const tags = Object.entries(mapping).map(([tag, ref]) =>
        `${JSON.stringify(tag)}, ${contractPackage}.${componentName(schemas, ref)}.class`,
      );
      return `      ${contractPackage}.${name}.class, new Union("${propertyName}", Map.of(${tags.join(', ')}))`;
    },
  );
  const entries = (pairs) =>
    pairs.map(([key, shape]) => `    table.put(${JSON.stringify(key)}, ${shapeSource(shape)});`).join('\n');
  return `package ${javaPackage};

import static ${javaPackage}.ResponseShape.alternative;
import static ${javaPackage}.ResponseShape.any;
import static ${javaPackage}.ResponseShape.array;
import static ${javaPackage}.ResponseShape.map;
import static ${javaPackage}.ResponseShape.object;
import static ${javaPackage}.ResponseShape.ref;

import java.util.HashMap;
import java.util.Map;

/**
 * The shape of every success response the contract declares, generated from its {@code required}
 * lists by {@code client/scripts/gen.mjs}. {@link ResponseCheck} reads it. Do not edit.
 */
final class ResponseShapes {
  private ResponseShapes() {}

  record Union(String tag, Map<String, Class<?>> variants) {}

  static final Map<Class<?>, Union> UNIONS = Map.of(
${unions.join(',\n')});

  /** Success body shape by operation, keyed {@code "METHOD /path/template"}. */
  static final Map<String, ResponseShape> OPERATIONS = operations();

  /** Shape by component schema name, for every component a success body can reach. */
  static final Map<String, ResponseShape> COMPONENTS = components();

  private static Map<String, ResponseShape> operations() {
    Map<String, ResponseShape> table = new HashMap<>();
${entries(operations)}
    return Map.copyOf(table);
  }

  private static Map<String, ResponseShape> components() {
    Map<String, ResponseShape> table = new HashMap<>();
${entries(components)}
    return Map.copyOf(table);
  }
}
`;
}

/** The component a `#/components/schemas/Name` reference names; a dangling reference stops generation. */
function componentName(schemas, ref) {
  if (typeof ref !== 'string') throw new Error('[gen] expected a named component reference');
  const name = ref.split('/').at(-1);
  if (!schemas[name]) throw new Error(`[gen] OpenAPI reference to missing component: ${name}`);
  return name;
}

/**
 * The shape of a schema as far as response checking needs it: the container kind a value must
 * have and the members an object requires, down through references. Scalars and opaque payloads
 * have no shape (null); the check judges presence and containers, the readers judge values.
 */
function responseShape(schemas, schema) {
  if (!schema || typeof schema !== 'object') return null;
  if (schema.$ref) {
    const name = componentName(schemas, schema.$ref);
    return isScalarSchema(schemas, schemas[name], new Set()) ? null : { ref: name };
  }
  if (schema.allOf) {
    if (schema.allOf.length !== 1) throw new Error('[gen] allOf with more than one schema has no response shape');
    return responseShape(schemas, schema.allOf[0]);
  }
  const alternatives = schema.anyOf ?? schema.oneOf;
  if (alternatives) {
    const objects = [];
    let scalar = false;
    for (const alternative of alternatives) {
      if (alternative.type === 'null') continue;
      const shape = responseShape(schemas, alternative);
      if (shape === null) scalar = true;
      else objects.push({ shape, consts: constMembers(schemas, alternative) });
    }
    if (objects.length === 0) return null;
    // A nullable reference is the reference: null itself is judged by the parent's nullable list.
    if (objects.length === 1 && !scalar && objects[0].consts.length === 0) return objects[0].shape;
    return { any: objects, scalar };
  }
  const types = [].concat(schema.type ?? []);
  if (types.includes('array')) {
    // Scalar lists retain null entries through boxed element types. Container
    // entries still require a non-null node for the nested shape walk.
    const arr = responseShape(schemas, schema.items);
    if (arr !== null && isNullable(schemas, schema.items)) throw new Error('[gen] nullable container items have no response shape');
    return { arr };
  }
  if (types.includes('object') || schema.properties) {
    if (isScalarSchema(schemas, schema, new Set())) return null;
    const additional =
      typeof schema.additionalProperties === 'object' ? responseShape(schemas, schema.additionalProperties) : null;
    if (typeof schema.additionalProperties === 'object' && isNullable(schemas, schema.additionalProperties)) {
      throw new Error('[gen] nullable map values have no response shape');
    }
    if (additional !== null && !schema.properties) return { map: additional };
    if (additional !== null) {
      throw new Error('[gen] a schema with both properties and structured additionalProperties has no response shape');
    }
    const required = schema.required ?? [];
    const members = Object.entries(schema.properties ?? {})
      .map(([name, property]) => [name, responseShape(schemas, property)])
      .filter(([, shape]) => shape !== null);
    return {
      obj: {
        required,
        nullable: required.filter((name) => isNullable(schemas, schema.properties?.[name])),
        members,
      },
    };
  }
  return null;
}

/** Whether a schema carries no container: a string, number, boolean, enum or opaque payload. */
function isScalarSchema(schemas, schema, seen) {
  if (!schema || typeof schema !== 'object') return true;
  if (schema.$ref) {
    const name = componentName(schemas, schema.$ref);
    if (seen.has(name)) return true;
    seen.add(name);
    return isScalarSchema(schemas, schemas[name], seen);
  }
  const alternatives = schema.anyOf ?? schema.oneOf ?? schema.allOf;
  if (alternatives) return alternatives.every((alternative) => isScalarSchema(schemas, alternative, seen));
  const types = [].concat(schema.type ?? []);
  if (types.includes('array')) return false;
  if (types.includes('object') || schema.properties) {
    return (
      !schema.required?.length &&
      !Object.keys(schema.properties ?? {}).length &&
      (typeof schema.additionalProperties !== 'object' || isScalarSchema(schemas, schema.additionalProperties, seen))
    );
  }
  return true;
}

/** The string `const` members that pick out one alternative of a union, by property name. */
function constMembers(schemas, alternative) {
  const resolved = alternative.$ref ? schemas[componentName(schemas, alternative.$ref)] : alternative;
  return Object.entries(resolved?.properties ?? {})
    .filter(([, property]) => typeof property?.const === 'string')
    .map(([name, property]) => [name, property.const]);
}

/** Whether a schema admits JSON null as a value of its own. */
function isNullable(schemas, schema) {
  if (!schema) return false;
  if (schema.$ref) return isNullable(schemas, schemas[componentName(schemas, schema.$ref)]);
  if ([].concat(schema.type ?? []).includes('null')) return true;
  return (schema.anyOf ?? schema.oneOf ?? []).some((alternative) => isNullable(schemas, alternative));
}

/** The Java expression that builds one shape node. */
function shapeSource(shape) {
  const text = (value) => JSON.stringify(value);
  if (shape.ref) return `ref(${text(shape.ref)})`;
  if (shape.arr !== undefined) return `array(${shape.arr === null ? 'null' : shapeSource(shape.arr)})`;
  if (shape.map) return `map(${shapeSource(shape.map)})`;
  if (shape.any) {
    const alternatives = shape.any.map(
      ({ shape: alternative, consts }) =>
        `alternative(${shapeSource(alternative)}${consts.map(([name, value]) => `, ${text(name)}, ${text(value)}`).join('')})`,
    );
    return `any(${shape.scalar}, ${alternatives.join(', ')})`;
  }
  const { required, nullable, members } = shape.obj;
  const memberArgs = members.map(([name, member]) => `, ${text(name)}, ${shapeSource(member)}`).join('');
  return `object(${text(required.join(' '))}, ${text(nullable.join(' '))}${memberArgs})`;
}

const [outputDir, javaPackage, openapiPath] = process.argv.slice(2);

if (!outputDir || !javaPackage || !openapiPath) {
  console.error('Usage: node scripts/gen.mjs <output-dir> <java-package> <openapi.yaml>');
  process.exit(1);
}

// Generated sources are an exact projection of the current contract. Remove
// stale files from an earlier target set so shrinking or renaming a generated
// type cannot leave a duplicate class that survives incremental Maven builds.
fs.rmSync(outputDir, { recursive: true, force: true });
fs.mkdirSync(outputDir, { recursive: true });

const openapi = parseDocument(fs.readFileSync(openapiPath, 'utf8')).toJS({ maxAliasCount: 0 });
if (openapi?.components?.schemas == null) {
  throw new Error('[gen] OpenAPI components.schemas is required');
}
const openapiSchemas = Object.keys(openapi.components.schemas).sort();
/** Convert camelCase field name to SCREAMING_SNAKE_CASE for the constant. */
function toConstantName(fieldName) {
  return 'JSON_FIELD_' + fieldName
    .replace(/([A-Z])/g, '_$1')
    .toUpperCase();
}

const JAVA_RESERVED_WORDS = new Set([
  'abstract', 'assert', 'boolean', 'break', 'byte', 'case', 'catch', 'char', 'class', 'const',
  'continue', 'default', 'do', 'double', 'else', 'enum', 'extends', 'final', 'finally', 'float',
  'for', 'goto', 'if', 'implements', 'import', 'instanceof', 'int', 'interface', 'long', 'native',
  'new', 'package', 'private', 'protected', 'public', 'return', 'short', 'static',
  'strictfp', 'super', 'switch', 'synchronized', 'this', 'throw', 'throws', 'transient', 'try',
  'void', 'volatile', 'while',
]);

/** Return a legal Java record-component name without changing its JSON field constant. */
function toJavaFieldName(fieldName) {
  return JAVA_RESERVED_WORDS.has(fieldName) ? `${fieldName}Value` : fieldName;
}

/** Column the generated Javadoc is wrapped at. */
const JAVADOC_WIDTH = 100;

/**
 * Render one markdown-flavored description paragraph as Javadoc-safe inline text.
 *
 * Schema descriptions use backtick code spans and sometimes `{@link ...}` fragments that are valid
 * in TypeScript docs but not here. Code spans become `{@code}` (or `<code>` when their braces do
 * not balance), links are rendered as code too, and everything else is escaped so no description
 * can open a tag, an inline tag, a block tag or end the comment. A code span's spaces become
 * non-breaking so wrapping never starts a line inside it; `wrapText` turns them back.
 */
function toJavadocInline(paragraph) {
  const flat = paragraph
    .replace(/\{@link\s+([^}]+?)\s*\}/g, (_, target) => `\`${target.trim()}\``)
    .replace(/\s+/g, ' ')
    .trim();
  const escapeText = (text) =>
    text
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/@/g, '&#64;')
      .replace(/\{/g, '&#123;')
      .replace(/\}/g, '&#125;')
      .replace(/\*\//g, '*&#47;');
  const balanced = (code) => {
    let depth = 0;
    for (const ch of code) {
      if (ch === '{') depth++;
      if (ch === '}' && --depth < 0) return false;
    }
    return depth === 0;
  };
  const unbreakable = (text) => text.replace(/ /g, ' ');
  return flat
    .split(/(`[^`]+`)/)
    .map((part) => {
      if (!/^`[^`]+`$/.test(part)) return escapeText(part);
      const code = part.slice(1, -1);
      return balanced(code) && !code.includes('*/')
        ? unbreakable(`{@code ${code}}`)
        : unbreakable(`<code>${escapeText(code)}</code>`);
    })
    .join('');
}

/** First paragraph of a schema description, as Javadoc-safe inline text. */
function firstParagraph(description) {
  return toJavadocInline(String(description).trim().split(/\n\s*\n/)[0]);
}

/**
 * Normalize a schema description into the Javadoc summary: its first paragraph. Longer text stays
 * in the schema; the summary is what a reader needs to place the type.
 */
function toJavadocSummary(description, fallback) {
  return firstParagraph(description || fallback);
}

/** Break text into lines of at most `width` columns, restoring the spaces inside code spans. */
function wrapText(text, width) {
  const lines = [];
  let line = '';
  for (const word of text.split(' ')) {
    if (line && line.length + 1 + word.length > width) {
      lines.push(line);
      line = word;
    } else {
      line = line ? `${line} ${word}` : word;
    }
  }
  if (line) lines.push(line);
  return lines.map((l) => l.replace(/ /g, ' '));
}

/**
 * Emit a Javadoc comment: the summary, then one `@param` per record component.
 *
 * @param {string} indent                          leading whitespace of the declaration
 * @param {string} summary                         inline Javadoc text for the type
 * @param {{name: string, text: string}[]} params  record components and their inline Javadoc text
 */
function javadocComment(indent, summary, params = []) {
  const width = JAVADOC_WIDTH - indent.length - 3;
  if (!params.length && summary.length + indent.length + 8 <= JAVADOC_WIDTH) {
    return `${indent}/** ${summary.replace(/ /g, ' ')} */`;
  }
  const lines = wrapText(summary, width);
  if (params.length) {
    lines.push('');
    for (const { name, text } of params) {
      const lead = `@param ${name} `;
      wrapText(text, width - lead.length).forEach((l, i) => lines.push(i === 0 ? lead + l : `    ${l}`));
    }
  }
  const body = lines.map((l) => (l ? `${indent} * ${l}` : `${indent} *`));
  return [`${indent}/**`, ...body, `${indent} */`].join('\n');
}

/**
 * The description a schema gives a property, looking through a reference or a single-variant
 * wrapper to the type it names when the property carries none of its own.
 *
 * @param {object} property                            the property schema
 * @param {(ref: string) => object|undefined} lookup   resolves a $ref to its schema
 */
function propertyDescription(property, lookup, seen = new Set()) {
  if (!property || typeof property !== 'object') return undefined;
  if (property.description) return property.description;
  if (typeof property.$ref === 'string' && !seen.has(property.$ref)) {
    seen.add(property.$ref);
    return propertyDescription(lookup(property.$ref), lookup, seen);
  }
  const variants = property.allOf || property.oneOf || property.anyOf;
  if (Array.isArray(variants)) {
    const named = variants.filter((variant) => variant.type !== 'null');
    if (named.length === 1) return propertyDescription(named[0], lookup, seen);
  }
  return undefined;
}

/** Record components whose contract schema gives no description; reported when a run finishes. */
const undocumentedComponents = [];

/**
 * Build the `@param` list for a record: each component's description from the contract schema.
 *
 * A component the schema leaves undescribed gets a plain statement of its shape and is reported by
 * name when generation finishes, so the gap is fixed in the contract and not hidden here.
 *
 * @param {string} owner                                                       record name
 * @param {{name: string, wireName: string, javaType: string, description?: string}[]} fields
 */
function componentParams(owner, fields) {
  return fields.map((field) => {
    if (field.description) return { name: field.name, text: firstParagraph(field.description) };
    undocumentedComponents.push(`${owner}.${field.wireName}`);
    return { name: field.name, text: describeShape(field) };
  });
}

/** Plain statement of a component's shape, for a field whose schema has no description. */
function describeShape({ wireName, javaType }) {
  const code = `{@code ${wireName}}`;
  const list = /^java\.util\.List<(.+)>$/.exec(javaType);
  if (list) return `The ${code} entries, each of type {@code ${list[1]}}, in contract order.`;
  const map = /^java\.util\.Map<String, (.+)>$/.exec(javaType);
  if (map) return `The ${code} entries, each of type {@code ${map[1]}}, keyed by name.`;
  if (javaType === 'boolean' || javaType === 'Boolean') return `The ${code} flag.`;
  return `The ${code} value.`;
}

function boxed(type) {
  switch (type) {
    case 'boolean': return 'Boolean';
    case 'double': return 'Double';
    case 'int': return 'Integer';
    default: return type;
  }
}

let generated = 0;

/**
 * Convert a declared wire token to an idiomatic Java constant name: words split at punctuation and
 * at camelCase boundaries, so `no-field` becomes NO_FIELD and `schemeScan` becomes SCHEME_SCAN.
 */
function enumConstant(value) {
  const constant = value
    .replace(/([a-z0-9])([A-Z])/g, '$1_$2')
    .replace(/([A-Z]+)([A-Z][a-z])/g, '$1_$2')
    .replace(/[^A-Za-z0-9]+/g, '_')
    .replace(/^_|_$/g, '')
    .toUpperCase();
  return /^\d/.test(constant) ? `VALUE_${constant}` : constant;
}

/** Derive a legal nested Java type name from a property location. */
function nestedTypeName(location) {
  const segment = location.split('.').at(-1).replace(/\[\]$/, 'Item');
  return segment
    .split(/[^A-Za-z0-9]+/)
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join('');
}

/**
 * Emit a contract enum as an expandable string enum: a final class extending the handwritten
 * ExpandableStringEnum base, in the shape of the Azure SDK's ExpandableStringEnum.
 *
 * The API contract is open-response and closed-request. A server may add a value to any enum, so
 * the class keeps the raw wire token instead of mapping it onto a fixed Java enum: fromString
 * decodes any token (a declared one to its canonical constant), toWire returns the token unchanged
 * so a value read from a response can be sent back, and the server rejects what a request may not
 * carry. fromWire stays strict for tokens a caller types in. The nested Value enum lists the
 * declared values plus UNKNOWN, for switch statements.
 *
 * @param {string} typeName       simple Java name of the class
 * @param {string} qualifiedName  name used in messages, e.g. "CrosswalkOutcome.Disposition"
 * @param {string[]} values       declared wire tokens
 * @param {string} description    schema description for the Javadoc summary
 * @param {boolean} nested        whether the class is a member of a generated record
 * @returns {string}              the class declaration, unindented
 */
// Names every generated contract enum declares itself: Value.UNKNOWN and two private indexes.
const RESERVED_ENUM_CONSTANTS = new Set(['UNKNOWN', 'BY_TOKEN', 'IN_ORDER']);

function enumDeclaration(typeName, qualifiedName, values, description, nested = false) {
  const tokensByConstant = new Map();
  const declared = values.map((value) => {
    const constant = enumConstant(value);
    if (RESERVED_ENUM_CONSTANTS.has(constant)) {
      throw new Error(
        `[gen] ${qualifiedName} declares the wire value "${value}", whose constant ${constant} ` +
          'collides with a member every contract enum declares',
      );
    }
    if (tokensByConstant.has(constant)) {
      throw new Error(
        `[gen] ${qualifiedName} declares the wire values "${tokensByConstant.get(constant)}" and ` +
          `"${value}", which both become the constant ${constant}`,
      );
    }
    tokensByConstant.set(constant, value);
    return { value, constant };
  });
  const valueMembers = declared.map(({ value, constant }) => `    /** The {@code ${value}} wire value. */\n    ${constant},`);
  valueMembers.push(
    '    /** A value this SDK version does not know: a newer server added it. */\n    UNKNOWN',
  );
  const constants = declared.map(
    ({ value, constant }) =>
      `  /** The {@code ${value}} wire value. */\n` +
      `  public static final ${typeName} ${constant} = new ${typeName}("${value}", Value.${constant});`,
  );
  const modifiers = nested ? 'public static final class' : 'public final class';
  return `/**
 * ${wrapText(toJavadocSummary(description, typeName), 96).join('\n * ')}
 *
 * <p>An expandable string enum: a newer server can add values, and one this SDK version does not
 * know keeps its wire token. See {@link ExpandableStringEnum}.
 */
${modifiers} ${typeName} extends ExpandableStringEnum<${typeName}.Value> {

  /** The values this SDK version knows, plus {@code UNKNOWN}, for use in a {@code switch}. */
  public enum Value {
${valueMembers.join('\n')}
  }

${constants.join('\n\n')}

  private static final java.util.Map<String, ${typeName}> BY_TOKEN =
      index(${declared.map(({ constant }) => constant).join(', ')});

  private static final java.util.List<${typeName}> IN_ORDER =
      java.util.List.copyOf(BY_TOKEN.values());

  private ${typeName}(String token, Value value) {
    super(token, value, value != Value.UNKNOWN);
  }

  /**
   * Decodes a wire token leniently, for a token read from a response.
   *
   * @param token the wire token
   * @return the canonical constant for a declared token, an instance carrying the token unchanged
   *     for any other, or {@code null} when {@code token} is {@code null}
   */
  public static ${typeName} fromString(String token) {
    if (token == null) return null;
    ${typeName} declared = BY_TOKEN.get(token);
    return declared != null ? declared : new ${typeName}(token, Value.UNKNOWN);
  }

  /**
   * Decodes a wire token strictly, for a token a caller supplies.
   *
   * @param token the wire token
   * @return the canonical constant, or {@code null} when {@code token} is {@code null}
   * @throws IllegalArgumentException when the token is not a declared value
   */
  public static ${typeName} fromWire(String token) {
    if (token == null) return null;
    ${typeName} declared = BY_TOKEN.get(token);
    if (declared == null) {
      throw new IllegalArgumentException("Unknown ${qualifiedName} wire value: " + token);
    }
    return declared;
  }

  /**
   * The declared values, in contract order.
   *
   * @return an immutable list of the declared constants; never includes an undeclared token
   */
  public static java.util.List<${typeName}> values() {
    return IN_ORDER;
  }
}`;
}

/** Emit a top-level wire enum source file. */
function generateEnum(className, values, description) {
  return `package ${javaPackage};\n\n${enumDeclaration(className, className, values, description)}\n`;
}

// Each tagged union is a sealed interface. Its records own the fields of their branch.
const owners = new Map();
for (const [name, schema] of Object.entries(openapi.components.schemas)) {
  if (!schema.discriminator) continue;
  for (const branch of unionBranches(openapi.components.schemas, name)) {
    if (owners.has(branch)) throw new Error(`[gen] multiple union owners for ${branch}`);
    owners.set(branch, name);
  }
}

function unionBranches(schemas, name) {
  const { oneOf, discriminator: { propertyName, mapping } } = schemas[name];
  const branches = oneOf.map(({ $ref }) => componentName(schemas, $ref));
  const tags = Object.create(null);
  for (const branch of branches) {
    const record = schemas[branch];
    const tag = record.properties?.[propertyName];
    const values = tag && (tag.$ref ? schemas[componentName(schemas, tag.$ref)] : tag);
    if (!record.required?.includes(propertyName) || !(values?.const || values?.enum)) {
      throw new Error(`[gen] ${branch} requires a declared ${propertyName} discriminator`);
    }
    for (const token of values.enum ?? [values.const]) {
      if (Object.hasOwn(tags, token) || mapping[token] !== `#/components/schemas/${branch}`) {
        throw new Error(`[gen] inconsistent discriminator mapping for ${name}.${token}`);
      }
      tags[token] = branch;
    }
  }
  if (Object.keys(tags).length !== Object.keys(mapping).length) {
    throw new Error(`[gen] unexpected discriminator in ${name}`);
  }
  return branches;
}

function generateUnion(name, schema) {
  const branches = unionBranches(openapi.components.schemas, name);
  const doc = javadocComment('', toJavadocSummary(schema.description, name));
  const [first, ...others] = branches.map((branch) => openapi.components.schemas[branch]);
  const methods = [];
  for (const [field, property] of Object.entries(first.properties)) {
    if (!others.every((branch) => branch.properties[field])) continue;
    const type = openapiType(property, `${name}.${field}`, first.required.includes(field));
    if (!others.every((branch) =>
      type === openapiType(branch.properties[field], `${name}.${field}`, branch.required.includes(field)))) continue;
    const commonDescription = others.every((branch) =>
      branch.properties[field].description === property.description);
    const summary = field === schema.discriminator.propertyName
      ? `The ${field} identifying this variant.`
      : toJavadocSummary(commonDescription && property.description, `The ${field} of this variant.`);
    const required = [first, ...others].every((branch) => branch.required.includes(field));
    const result = required ? '' : ', or {@code null} when absent';
    const comment = wrapText(summary, JAVADOC_WIDTH - 5).map((line) => `   * ${line}`).join('\n');
    methods.push(`  /**
${comment}
   *
   * @return the {@code ${field}} value${result}
   */
  ${type} ${toJavaFieldName(field)}();`);
  }
  return `package ${javaPackage};\n\n${doc}\npublic sealed interface ${name} permits ${branches.join(', ')} {\n${methods.join('\n')}\n}\n`;
}

/** Return every token from one closed string branch, or null for another shape. */
function closedStringValues(schema) {
  if (schema.$ref) {
    const name = schema.$ref.split('/').at(-1);
    const referenced = openapi.components.schemas[name];
    return referenced ? closedStringValues(referenced) : null;
  }
  if (schema.type !== 'string') return null;
  if (Array.isArray(schema.enum) && schema.enum.every((value) => typeof value === 'string')) {
    return schema.enum;
  }
  return typeof schema.const === 'string' ? [schema.const] : null;
}

/** Flatten an enum-ref plus string-const union into one closed string schema. */
function flattenClosedStringUnion(schema) {
  const variants = schema.oneOf || schema.anyOf;
  if (!variants) return null;
  const values = variants.map(closedStringValues);
  if (values.some((value) => value == null)) return null;
  return {
    ...schema,
    type: 'string',
    enum: [...new Set(values.flat())],
    oneOf: undefined,
    anyOf: undefined,
  };
}

/** Return the only non-null variant of an explicit OAS 3.1 nullable union. */
function nullableVariant(schema) {
  const variants = schema.oneOf || schema.anyOf;
  if (!Array.isArray(variants) || variants.length !== 2) return null;
  const nullBranches = variants.filter(
    (variant) => variant.type === 'null' && Object.keys(variant).length === 1,
  );
  if (nullBranches.length !== 1) return null;
  return variants.find((variant) => variant !== nullBranches[0]);
}

function openapiType(schema, location, required = false, nestedTypes = null) {
  if (schema.$ref) {
    const name = schema.$ref.split('/').at(-1);
    const referenced = openapi.components.schemas[name];
    // OpenAPI aliases do not have a distinct Java runtime identity. Bind the
    // field to the canonical referenced record instead of inventing a wrapper.
    if (referenced?.type === 'array' || referenced?.$ref) return openapiType(referenced, location, required, nestedTypes);
    if (referenced?.type === 'object' && !referenced.properties && referenced.additionalProperties) {
      const valueType = boxed(
        openapiType(referenced.additionalProperties, `${name}.*`, true, nestedTypes),
      );
      return `java.util.Map<String, ${valueType}>`;
    }
    return name;
  }
  if (schema.oneOf || schema.anyOf) {
    const nullable = nullableVariant(schema);
    if (nullable) return openapiType(nullable, location, false, nestedTypes);
    const flattened = flattenClosedStringUnion(schema);
    if (flattened) return openapiType(flattened, location, required, nestedTypes);
    throw new Error(`[gen] unsupported public union at ${location}`);
  }
  if (schema.allOf) {
    if (schema.allOf.length !== 1) throw new Error(`[gen] unsupported public allOf at ${location}`);
    return openapiType(schema.allOf[0], location, required, nestedTypes);
  }
  if (Array.isArray(schema.type)) {
    if (schema.type.length === 2 && schema.type.includes('null')) {
      const nonNullType = schema.type.find((type) => type !== 'null');
      return openapiType({ ...schema, type: nonNullType }, location, false, nestedTypes);
    }
  }
  if (schema.enum) {
    if (!nestedTypes) throw new Error(`[gen] inline enum outside a record at ${location}`);
    const name = nestedTypeName(location);
    nestedTypes.set(name, { kind: 'enum', name, schema });
    return name;
  }
  if (schema.type === 'array') {
    return `java.util.List<${boxed(openapiType(schema.items || {}, `${location}[]`, true, nestedTypes))}>`;
  }
  if (schema.type === 'object') {
    if (schema.properties) {
      if (!nestedTypes) throw new Error(`[gen] anonymous object outside a record at ${location}`);
      const name = nestedTypeName(location);
      nestedTypes.set(name, { kind: 'record', name, schema, location });
      return name;
    }
    const itemType = openapiType(schema.additionalProperties ?? {}, `${location}.*`, true, nestedTypes);
    return `java.util.Map<String, ${boxed(itemType)}>`;
  }
  if (schema.type === 'string') return 'String';
  if (schema.const != null) return typeof schema.const === 'string' ? 'String' : 'Object';
  if (schema.type === 'integer') return required ? 'int' : 'Integer';
  if (schema.type === 'number') return required ? 'double' : 'Double';
  if (schema.type === 'boolean') return required ? 'boolean' : 'Boolean';
  if (!schema.type && !schema.properties) return 'Object';
  throw new Error(`[gen] unsupported OpenAPI shape at ${location}: ${JSON.stringify(schema)}`);
}

/** Resolve an OpenAPI `#/components/schemas/Name` reference to its schema. */
function lookupOpenapiComponent(ref) {
  return openapi.components.schemas[ref.split('/').at(-1)];
}

function generateOpenapiRecord(className, schema) {
  const parent = owners.has(className) ? ` implements ${owners.get(className)}` : '';
  if (schema.type !== 'object' || !schema.properties) {
    throw new Error(`[gen] public component ${className} is not a supported object record`);
  }
  const nestedTypes = new Map();
  const required = new Set(schema.required || []);
  const fields = Object.entries(schema.properties).map(([field, value]) => ({
    name: toJavaFieldName(field),
    wireName: field,
    javaType: openapiType(value, `${className}.${field}`, required.has(field), nestedTypes),
    description: propertyDescription(value, lookupOpenapiComponent),
  }));
  const params = fields.map((field) => `    ${field.javaType} ${field.name}`).join(',\n');
  const classDoc = javadocComment('', toJavadocSummary(schema.description, className), componentParams(className, fields));
  const constants = fields.flatMap((field) => [
    `    /** JSON field name for {@code ${field.wireName}}. */`,
    `    public static final String ${toConstantName(field.wireName)} = "${field.wireName}";`,
  ]);
  const generatedNested = new Set();
  const nestedSources = [];
  function emitNested(type) {
    if (generatedNested.has(type.name)) return;
    generatedNested.add(type.name);
    if (type.kind === 'enum') {
      const declaration = enumDeclaration(
        type.name,
        `${className}.${type.name}`,
        type.schema.enum,
        type.schema.description,
        true,
      );
      nestedSources.push(
        declaration
          .split('\n')
          .map((line) => (line ? `  ${line}` : line))
          .join('\n'),
      );
      return;
    }
    const childRequired = new Set(type.schema.required || []);
    const childFields = Object.entries(type.schema.properties).map(([field, value]) => ({
      name: toJavaFieldName(field),
      wireName: field,
      description: propertyDescription(value, lookupOpenapiComponent),
      javaType: openapiType(
        value,
        `${type.location}.${field}`,
        childRequired.has(field),
        nestedTypes,
      ),
    }));
    const childParams = childFields
      .map((field) => `      ${field.javaType} ${field.name}`)
      .join(',\n');
    const nestedDoc = javadocComment(
      '  ',
      toJavadocSummary(type.schema.description, type.name),
      componentParams(`${className}.${type.name}`, childFields),
    );
    nestedSources.push(`${nestedDoc}\n  public record ${type.name}(\n${childParams}\n  ) {}`);
  }
  // Resolving one nested record can discover deeper nested records or enums.
  for (const type of nestedTypes.values()) emitNested(type);
  const body = [constants.join('\n'), ...nestedSources].filter(Boolean).join('\n\n');
  return `package ${javaPackage};\n\n${classDoc}\npublic record ${className}(\n${params}\n)${parent} {\n\n${body}\n}\n`;
}

for (const name of openapiSchemas) {
  const schema = openapi.components.schemas[name];
  if (schema.$ref || schema.type === 'array') continue;
  if (schema.type === 'object' && !schema.properties && schema.additionalProperties) continue;
  // A union of string constants is a closed string enum, however the contract spells it.
  const closedStrings = schema.enum
    ? schema
    : typeof schema.const === 'string' && schema.type === 'string'
      ? { ...schema, enum: [schema.const] }
      : flattenClosedStringUnion(schema);
  const source = closedStrings
    ? generateEnum(name, closedStrings.enum, schema.description)
    : schema.discriminator ? generateUnion(name, schema) : generateOpenapiRecord(name, schema);
  fs.writeFileSync(path.join(outputDir, `${name}.java`), source, 'utf8');
  console.log(`[gen] generated ${name}.java from reviewed OpenAPI graph`);
  generated++;
}

console.log(`[gen] done: ${generated} classes written to ${outputDir}`);
if (undocumentedComponents.length) {
  const owners = [...new Set(undocumentedComponents.map((component) => component.split('.')[0]))];
  console.log(
    `[gen] ${undocumentedComponents.length} record components in ${owners.length} records have no ` +
      `description in the contract schemas and carry a shape-only @param. Records: ${owners.join(', ')}`,
  );
}
