#!/usr/bin/env node
/**
 * Dependency quarantine gate.
 *
 * Refuses third-party artifacts that were published inside a quarantine window,
 * so a freshly compromised release has to sit on its registry for a while before
 * it can enter this repository's dependency tree. First-party artifacts are
 * exempt: a library published minutes ago must still be consumable by its
 * sibling repositories.
 *
 * Three sources are checked, all reading the exact versions that would be used:
 *
 *   - The dependency closure of every reactor module in every scope, test
 *     included, from the license-maven-plugin aggregate report
 *     (`target/dependency-age/dependencies.txt`).
 *   - Every build plugin and each plugin's own dependencies, from the
 *     maven-dependency-plugin `resolve-plugins` listing
 *     (`target/dependency-age/plugins.txt`).
 *   - `tools/package-lock.json`, the pinned generator toolchain, against the npm
 *     registry's per-version publish times.
 *
 * CI writes both Maven reports with one resolve-only Maven run before the build
 * executes anything, then runs this gate. Maven artifacts are dated by the
 * Last-Modified time Maven Central serves for the version's .pom, which is the
 * time the version was published there; Maven has no lockfile, the poms pin
 * every version, and these reports are the resolved set.
 *
 * The gate judges what an npm change brings into the tree. An npm artifact
 * inside the window that the base lockfile already holds, with the same name,
 * version, registry origin and integrity, is not entering in this change and is
 * admitted without a query. An npm artifact inside the window is otherwise
 * admitted as a security fix, on affirmative evidence only, and only when it
 * comes from the public npm origin (the origin of `--registry`, default
 * https://registry.npmjs.org; the first-party allowlist declares no mirror). An
 * artifact from any other origin keeps the ordinary window and OSV is not asked
 * about it. The replaced versions are those the same lockfile held at the base
 * from the same registry and no longer holds. OSV is asked about each replaced version (records
 * without `affected` are completed from `GET /v1/vulns/{id}` and validated like
 * a query record; withdrawn ones are dropped). The candidate must have an
 * integrity and a semver version. At least one advisory must have an `affected`
 * entry naming exactly this package and ecosystem that contains a replaced
 * version (entries with no `package`, or for another package or ecosystem, are
 * ignored), and for every such
 * advisory the `fixed` event that closes the interval holding the replaced
 * version must sit at or below the candidate, with the candidate outside every
 * range and `versions` list of every entry for this package. `versions` values
 * are compared as semantic versions, so build metadata does not distinguish
 * them. The advisory is unresolved and the package refused when an entry for
 * this package has an open interval, `last_affected`, `limit`, an unparseable
 * event, a missing `introduced` or a `versions` value that is not semver, when
 * it has no SEMVER or ECOSYSTEM range and no `versions` list (GIT only), or when
 * a `versions` list is the only evidence that the replaced version is affected.
 * A GIT-only entry whose list omits the replaced version does not apply. Ranges
 * of other types (GIT) carry commit hashes, give no evidence and are skipped
 * beside a SEMVER or ECOSYSTEM range in the same entry. The candidate's own OSV query must return no advisory. A malformed answer, an
 * unreachable source or more pages than the limit refuses with "could not
 * confirm a security fix". Each admission names the advisory ids and the fixed
 * version covering the candidate. A new package, an unreadable base or a base
 * that cannot be found admits nothing, and a missing base is reported in one
 * line. Versions are ordered by semantic versioning (`semver.mjs`).
 *
 * Maven artifacts have no lockfile, so a base cannot be established for them:
 * one inside the window is always refused.
 *
 * With no base ref given, the gate takes its base from the GitHub Actions event
 * file at `GITHUB_EVENT_PATH`: `pull_request.base.sha` for a pull request,
 * `before` for a push (an all-zero or malformed sha names no base). That exact
 * commit is compared, fetched alone with `git fetch --no-tags --depth=1 origin
 * <sha>` when the checkout lacks it. A given base ref is compared at its merge
 * base with HEAD; when history cannot produce one there is no base.
 *
 * Lookups run a few at a time. Each request has a timeout, a request that fails
 * in a way that can pass on another try (no answer, 408, 429, 5xx) is retried a
 * bounded number of times, and the run as a whole has an overall bound. A
 * registry that cannot be read, or an artifact with no publish time, fails the
 * gate; nothing is assumed old. Each offender is listed with the time its window
 * clears.
 *
 * Usage:
 *
 *     node scripts/check-dependency-age.mjs [--days=N] [--closure=PATH]
 *         [--plugins=PATH] [--npm-lockfile=PATH] [--central=URL] [--registry=URL]
 *         [--first-party-registry=URL,URL,...] [--base-ref=REF] [--advisory-api=URL]
 *
 * Each flag also has an environment form, which is what the tests use:
 * EZCLASSIFY_DEPENDENCY_AGE_DAYS, _CLOSURE, _PLUGINS, _NPM_LOCKFILE, _CENTRAL,
 * _REGISTRY, _FIRST_PARTY_REGISTRIES, _BASE_REF (BASE_SHA is used when it is absent), _ADVISORY_API (the OSV endpoint),
 * _OVERALL_TIMEOUT_MS and _RETRY_DELAY_MS.
 */
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { basename, dirname, resolve } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';

import { compareSemver, parseSemver } from './semver.mjs';

const DEFAULT_DAYS = 7;
const MS_PER_DAY = 86_400_000;
const REQUEST_TIMEOUT_MS = 20_000;
const REQUEST_ATTEMPTS = 3;
const DEFAULT_RETRY_DELAY_MS = 1_000;
const LOOKUP_CONCURRENCY = 8;
const DEFAULT_OVERALL_TIMEOUT_MS = 5 * 60_000;
const DEFAULT_CENTRAL = 'https://repo1.maven.org/maven2';
const DEFAULT_NPM_REGISTRY = 'https://registry.npmjs.org';
const DEFAULT_ADVISORY_API = 'https://api.osv.dev';
const MAX_ADVISORY_PAGES = 10;
const DEFAULT_FIRST_PARTY_REGISTRIES = ['https://npm.pkg.github.com'];
const FIRST_PARTY_MAVEN_GROUP = 'com.ezclassify';
const FIRST_PARTY_NPM_PREFIX = '@ezclassify/';
const ENV = 'EZCLASSIFY_DEPENDENCY_AGE_';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');

const FLAGS = {
  days: 'DAYS',
  closure: 'CLOSURE',
  plugins: 'PLUGINS',
  'npm-lockfile': 'NPM_LOCKFILE',
  central: 'CENTRAL',
  registry: 'REGISTRY',
  'first-party-registry': 'FIRST_PARTY_REGISTRIES',
  'base-ref': 'BASE_REF',
  'advisory-api': 'ADVISORY_API',
};

function envInteger(name, fallback, allowZero = false) {
  const raw = process.env[ENV + name];
  const value = raw === undefined ? fallback : Number(raw);
  if (!Number.isInteger(value) || value < 0 || (value === 0 && !allowZero)) {
    throw new Error(`${ENV}${name} must be a ${allowZero ? 'non-negative' : 'positive'} integer, got "${raw}".`);
  }
  return value;
}

function parseOptions(argv) {
  const flags = {};
  for (const arg of argv) {
    const match = /^--([a-z-]+)=(.+)$/.exec(arg);
    if (!match || !(match[1] in FLAGS)) {
      throw new Error(
        `Unrecognized argument "${arg}". Usage: check-dependency-age.mjs [--days=N] [--closure=PATH] ` +
          '[--plugins=PATH] [--npm-lockfile=PATH] [--central=URL] [--registry=URL] [--first-party-registry=URL,...] ' +
          '[--base-ref=REF] [--advisory-api=URL]',
      );
    }
    flags[match[1]] = match[2];
  }
  const pick = (flag) => flags[flag] ?? process.env[ENV + FLAGS[flag]];
  const days = Number(pick('days') ?? DEFAULT_DAYS);
  if (!Number.isFinite(days) || days < 0) {
    throw new Error(`Quarantine window must be a non-negative number of days, got "${pick('days')}".`);
  }
  const trimSlashes = (url) => url.replace(/\/+$/, '');
  const firstParty = (pick('first-party-registry')?.split(',') ?? DEFAULT_FIRST_PARTY_REGISTRIES)
    .map((entry) => entry.trim())
    .filter(Boolean)
    .map((entry) => new URL(entry).origin);
  return {
    days,
    overallMs: envInteger('OVERALL_TIMEOUT_MS', DEFAULT_OVERALL_TIMEOUT_MS),
    retryDelayMs: envInteger('RETRY_DELAY_MS', DEFAULT_RETRY_DELAY_MS, true),
    closure: resolve(pick('closure') ?? resolve(root, 'target/dependency-age/dependencies.txt')),
    plugins: resolve(pick('plugins') ?? resolve(root, 'target/dependency-age/plugins.txt')),
    npmLockfile: resolve(pick('npm-lockfile') ?? resolve(root, 'tools/package-lock.json')),
    central: trimSlashes(pick('central') ?? DEFAULT_CENTRAL),
    registry: trimSlashes(pick('registry') ?? DEFAULT_NPM_REGISTRY),
    firstParty: new Set(firstParty),
    advisoryApi: trimSlashes(pick('advisory-api') ?? DEFAULT_ADVISORY_API),
    baseRef: pick('base-ref') || process.env.BASE_SHA || undefined,
  };
}

function isFirstPartyGroup(group) {
  return group === FIRST_PARTY_MAVEN_GROUP || group.startsWith(`${FIRST_PARTY_MAVEN_GROUP}.`);
}

function addMaven(found, group, artifact, version) {
  if (isFirstPartyGroup(group)) return;
  found.set(`${group}:${artifact}:${version}`, { kind: 'maven', group, artifact, version });
}

/**
 * Third-party Maven coordinates from the license aggregate report. Lines look like
 * `(Apache-2.0) Gson (com.google.code.gson:gson:2.14.0 - https://...)`.
 */
function readMavenClosure(path, found) {
  const before = found.size;
  for (const raw of readFileSync(path, 'utf8').split('\n')) {
    const match = raw.trim().match(/\(([\w.-]+):([\w.-]+):([\w.-]+)(?: - \S+)?\)$/);
    if (match) addMaven(found, match[1], match[2], match[3]);
  }
  if (found.size === before) {
    throw new Error(`Parsed no third-party artifacts from ${path}; refusing to pass an empty check.`);
  }
}

/**
 * Plugins and their dependencies from `dependency:resolve-plugins`. Entries are
 * indented `group:artifact:type:version` or `group:artifact:type:classifier:version`
 * lines; the version is always the last field.
 */
function readMavenPlugins(path, found) {
  let plugins = 0;
  for (const raw of readFileSync(path, 'utf8').split('\n')) {
    if (!/^\s/.test(raw)) continue;
    const fields = raw.trim().split(':');
    if (fields.length < 4 || fields.length > 5 || !fields.every((field) => /^[\w.-]+$/.test(field))) continue;
    plugins += 1;
    addMaven(found, fields[0], fields[1], fields.at(-1));
  }
  if (plugins === 0) {
    throw new Error(`Parsed no plugins from ${path}; refusing to pass an empty check.`);
  }
}

/** Third-party npm packages a lockfile would install, one entry per artifact (name, version, registry origin and integrity). */
function readNpmLockfile(path, options) {
  return parseNpmLockfile(readFileSync(path, 'utf8'), options);
}

function parseNpmLockfile(text, options) {
  const lock = JSON.parse(text);
  const found = new Map();
  for (const [key, entry] of Object.entries(lock.packages ?? {})) {
    if (key === '' || entry.link === true || !key.includes('node_modules/')) continue;
    if (typeof entry.version !== 'string') continue;
    const name = entry.name ?? key.slice(key.lastIndexOf('node_modules/') + 'node_modules/'.length);
    let registry = options.registry;
    if (typeof entry.resolved === 'string') {
      let url;
      try {
        url = new URL(entry.resolved);
      } catch {
        continue;
      }
      // A git or file dependency has no registry to ask.
      if (url.protocol !== 'http:' && url.protocol !== 'https:') continue;
      registry = url.origin;
    }
    if (name.startsWith(FIRST_PARTY_NPM_PREFIX) && (entry.resolved === undefined || options.firstParty.has(registry))) {
      continue;
    }
    found.set(`${name}@${entry.version} ${registry} ${entry.integrity ?? ''}`, {
      kind: 'npm',
      name,
      version: entry.version,
      registry,
      integrity: entry.integrity,
    });
  }
  return [...found.values()];
}

const describe = (cause) => (cause instanceof Error ? cause.message : String(cause));
const retryableStatus = (status) => status === 408 || status === 429 || status >= 500;

/**
 * Fetches `url`, retrying an unanswered request or a retryable status up to
 * REQUEST_ATTEMPTS times. Retries stop as soon as the overall deadline fires.
 * Resolves to an ok response; anything else throws with `what` in the message.
 */
async function request(url, { method, accept, body, source = 'registry', purpose = 'its publish date' }, options, deadline, what) {
  let failure;
  for (let attempt = 1; attempt <= REQUEST_ATTEMPTS; attempt += 1) {
    if (attempt > 1) {
      try {
        await sleep(options.retryDelayMs * (attempt - 1), undefined, { signal: deadline });
      } catch {
        break;
      }
    }
    let response;
    try {
      response = await fetch(url, {
        method,
        body: body === undefined ? undefined : JSON.stringify(body),
        headers: { accept, ...(body === undefined ? {} : { 'content-type': 'application/json' }) },
        signal: AbortSignal.any([AbortSignal.timeout(REQUEST_TIMEOUT_MS), deadline]),
      });
    } catch (cause) {
      failure = `Could not reach the ${source} to check ${what}: ${describe(cause)}`;
      if (deadline.aborted) break;
      continue;
    }
    if (response.ok) return response;
    failure = `The ${source} answered ${response.status} for ${what}; cannot confirm ${purpose}.`;
    if (!retryableStatus(response.status)) break;
  }
  throw new Error(failure);
}

/**
 * Publish time in epoch milliseconds, or null when the registry does not say.
 * Central serves each published file with a Last-Modified time equal to the
 * time it was published, which is the timestamp its search index reports.
 */
async function mavenPublishTime(entry, options, deadline) {
  const { group, artifact, version } = entry;
  const url = `${options.central}/${group.replaceAll('.', '/')}/${artifact}/${version}/${artifact}-${version}.pom`;
  const response = await request(url, { method: 'HEAD', accept: '*/*' }, options, deadline, label(entry));
  const parsed = Date.parse(response.headers.get('last-modified') ?? '');
  return Number.isNaN(parsed) ? null : parsed;
}

async function npmPublishTime(entry, options, deadline, cache) {
  const key = `${entry.registry} ${entry.name}`;
  if (!cache.has(key)) {
    const url = `${entry.registry}/${entry.name.replace('/', '%2f')}`;
    cache.set(
      key,
      (async () => {
        const response = await request(url, { method: 'GET', accept: 'application/json' }, options, deadline, entry.name);
        try {
          return await response.json();
        } catch {
          throw new Error(`Registry returned unreadable JSON for ${entry.name}; cannot confirm its publish date.`);
        }
      })(),
    );
  }
  const times = (await cache.get(key))?.time;
  const parsed = Date.parse(times?.[entry.version]);
  return Number.isNaN(parsed) ? null : parsed;
}

/** OSV's name for the one ecosystem the gate admits early. */
const OSV_NPM = 'npm';

/** `affected`, when present, is a list of objects. */
function validateAffected(record, malformed) {
  if (record.affected !== undefined && (!Array.isArray(record.affected) || !record.affected.every(isPlainObject))) {
    throw malformed(`${record.id} has a malformed affected list`);
  }
}

function isPlainObject(value) {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** True for a withdrawn record; a `withdrawn` that is not a string is malformed. */
function isWithdrawn(record, malformed) {
  if (record.withdrawn === undefined) return false;
  if (typeof record.withdrawn !== 'string') throw malformed(`${record.id} has a malformed withdrawn time`);
  return true;
}

/** One OSV JSON answer, read with the request timeout, retries and overall bound. */
async function advisoryJson(url, body, what, options, deadline) {
  const response = await request(
    url,
    {
      method: body === undefined ? 'GET' : 'POST',
      accept: 'application/json',
      source: 'advisory source',
      purpose: 'a security fix',
      body,
    },
    options,
    deadline,
    what,
  );
  try {
    return await response.json();
  } catch {
    throw new Error(`The advisory source sent unreadable JSON for ${what}.`);
  }
}

/**
 * Reads one OSV advisory list: the records OSV holds against one exact npm
 * version, withdrawn ones left out. The answer is validated as the documented
 * envelope, and anything else (a wrong shape, a malformed continuation token,
 * more pages than MAX_ADVISORY_PAGES) throws, so a broken or partial source can
 * never read as "no advisories". A record with no `affected` list is replaced by
 * its `GET /v1/vulns/{id}` record when `complete` is set; that record needs the
 * requested id, an `affected` list and its own withdrawal status.
 */
async function fetchAdvisories(entry, version, options, deadline, complete) {
  const what = `advisories for ${entry.name}@${version}`;
  const malformed = (detail) => new Error(`The advisory source sent a malformed answer for ${what}: ${detail}.`);
  const records = [];
  let pageToken;
  for (let page = 0; page < MAX_ADVISORY_PAGES; page += 1) {
    const document = await advisoryJson(
      `${options.advisoryApi}/v1/query`,
      {
        version,
        package: { name: entry.name, ecosystem: OSV_NPM },
        ...(pageToken === undefined ? {} : { page_token: pageToken }),
      },
      what,
      options,
      deadline,
    );
    if (!isPlainObject(document)) throw malformed('the body is not an object');
    if (document.vulns !== undefined && !Array.isArray(document.vulns)) throw malformed('vulns is not an array');
    for (const vuln of document.vulns ?? []) {
      if (!isPlainObject(vuln) || typeof vuln.id !== 'string' || vuln.id === '') {
        throw malformed('an advisory has no string id');
      }
      records.push(vuln);
    }
    const token = document.next_page_token;
    if (token === undefined) {
      const active = [];
      for (const record of records) {
        if (isWithdrawn(record, malformed)) continue;
        validateAffected(record, malformed);
        if (record.affected !== undefined || !complete) {
          active.push(record);
          continue;
        }
        // The detailed record is validated as strictly as a query record, and
        // its own withdrawal status decides.
        const detail = await advisoryJson(
          `${options.advisoryApi}/v1/vulns/${encodeURIComponent(record.id)}`,
          undefined,
          `advisory ${record.id}`,
          options,
          deadline,
        );
        if (!isPlainObject(detail) || detail.id !== record.id) throw malformed(`the record for ${record.id} is not that advisory`);
        if (detail.affected === undefined) throw malformed(`${record.id} has no affected list`);
        validateAffected(detail, malformed);
        if (!isWithdrawn(detail, malformed)) active.push(detail);
      }
      return active;
    }
    if (typeof token !== 'string' || token === '') throw malformed('next_page_token is not a non-empty string');
    pageToken = token;
  }
  throw new Error(`The advisory source sent more than ${MAX_ADVISORY_PAGES} pages for ${what}, so the list is incomplete.`);
}

/**
 * What one complete advisory record says about a replaced version and the
 * candidate that replaces it, for the package named by `entry`. Only `affected`
 * entries that name exactly this package and ecosystem count. Returns
 * `{ kind: 'unproven' }` when the record cannot be settled (a range this gate
 * cannot evaluate, the candidate affected by any entry, or the replaced version
 * affected without a `fixed` event that closes its own interval at or below the
 * candidate), `{ kind: 'unrelated' }` when every matching entry evaluates and
 * none contains the replaced version, and `{ kind: 'fixed', fixed }` otherwise,
 * `fixed` being the greatest closing version of the intervals that contain the
 * replaced version. A fix closing a different interval is not credited, a
 * `versions` list gives no fix, and GIT ranges play no part.
 */
function judgeAdvisory(record, entry, replacedText, candidateText) {
  const replaced = parseSemver(replacedText);
  const candidate = parseSemver(candidateText);
  let related = false;
  let closing = null;
  for (const affected of record.affected ?? []) {
    const pkg = affected.package;
    if (!isPlainObject(pkg) || pkg.name !== entry.name || pkg.ecosystem !== OSV_NPM) continue;
    if (affected.versions !== undefined && !Array.isArray(affected.versions)) return { kind: 'unproven' };
    if (affected.ranges !== undefined && !Array.isArray(affected.ranges)) return { kind: 'unproven' };
    // `versions` values are compared as semantic versions, so build metadata
    // does not distinguish them; a value that is not semver cannot be compared
    // and leaves the advisory unresolved.
    const listed = [];
    for (const text of affected.versions ?? []) {
      const version = parseSemver(text);
      if (version === null) return { kind: 'unproven' };
      listed.push(version);
    }
    const isListed = (version) => listed.some((item) => compareSemver(item, version) === 0);
    if (isListed(candidate)) return { kind: 'unproven' };
    let contains = isListed(replaced);
    let fixedFromRange = true;
    let intervals = false;
    let evaluated = false;
    for (const range of affected.ranges ?? []) {
      if (!isPlainObject(range)) return { kind: 'unproven' };
      if (range.type !== 'SEMVER' && range.type !== 'ECOSYSTEM') continue;
      evaluated = true;
      const events = parseRangeEvents(range.events);
      if (events === null) return { kind: 'unproven' };
      if (affectedByEvents(events, candidate)) return { kind: 'unproven' };
      if (!affectedByEvents(events, replaced)) continue;
      contains = true;
      intervals = true;
      const end = intervalEnd(events, replaced);
      if (end === null || end.kind !== 'fixed' || compareEvent(end.version, candidate) > 0) {
        fixedFromRange = false;
      } else if (closing === null || compareEvent(end.version, closing.version) > 0) {
        closing = end;
      }
    }
    // An entry for this package with no range this gate can evaluate (GIT only)
    // is settled by its `versions` list, or is unresolved without one.
    if (!evaluated && affected.versions === undefined) return { kind: 'unproven' };
    if (!contains) continue;
    related = true;
    // A version list alone, or an interval that is open or closes late, is no fix.
    if (!intervals || !fixedFromRange) return { kind: 'unproven' };
  }
  return related ? { kind: 'fixed', fixed: closing.text } : { kind: 'unrelated' };
}

/** The event that closes the interval of `events` containing `version`, or null. */
function intervalEnd(events, version) {
  return orderEvents(events).find((event) => compareEvent(event.version, version) > 0) ?? null;
}

function orderEvents(events) {
  return [...events].sort((a, b) => compareEvent(a.version, b.version) || (a.kind === 'fixed') - (b.kind === 'fixed'));
}

/**
 * Events of a SEMVER or ECOSYSTEM range as `{ kind, version, text }`, `version`
 * being "ZERO" for `introduced: "0"`, or null when the range gives no usable
 * evidence (anything but single-key `introduced` and `fixed` events,
 * `last_affected`, `limit`, a version that is not semver, or no `introduced`).
 */
function parseRangeEvents(events) {
  if (!Array.isArray(events)) return null;
  const parsed = [];
  for (const event of events) {
    if (!isPlainObject(event)) return null;
    const keys = Object.keys(event);
    if (keys.length !== 1 || (keys[0] !== 'introduced' && keys[0] !== 'fixed')) return null;
    const kind = keys[0];
    const text = event[kind];
    if (kind === 'introduced' && text === '0') {
      parsed.push({ kind, version: 'ZERO', text });
      continue;
    }
    const version = parseSemver(text);
    if (version === null) return null;
    parsed.push({ kind, version, text });
  }
  return parsed.some((event) => event.kind === 'introduced') ? parsed : null;
}

function compareEvent(a, b) {
  if (a === 'ZERO' || b === 'ZERO') return (a === 'ZERO' ? 0 : 1) - (b === 'ZERO' ? 0 : 1);
  return compareSemver(a, b);
}

/** OSV's range evaluation: affected from an `introduced`, clear from a `fixed`. */
function affectedByEvents(events, version) {
  let affected = false;
  for (const event of orderEvents(events)) {
    if (compareEvent(event.version, version) > 0) break;
    affected = event.kind === 'introduced';
  }
  return affected;
}

/** One git command in `directory`, with the request timeout; throws when git fails. */
function git(directory, ...args) {
  return execFileSync('git', ['-C', directory, ...args], {
    encoding: 'utf8',
    timeout: REQUEST_TIMEOUT_MS,
    maxBuffer: 256 * 1024 * 1024,
    stdio: ['ignore', 'pipe', 'ignore'],
  });
}

/**
 * The exact commit this run is compared against when no base was given, from
 * the GitHub Actions event file, or null: `pull_request.base.sha` for a pull
 * request, `before` for a push (all zeros for a new branch). The commit is
 * fetched alone, at depth 1, when the shallow checkout lacks it.
 */
function discoverBaseCommit(directory) {
  try {
    const eventPath = process.env.GITHUB_EVENT_PATH;
    if (!eventPath) return null;
    const event = JSON.parse(readFileSync(eventPath, 'utf8'));
    const sha = isPlainObject(event?.pull_request) ? event.pull_request.base?.sha : event?.before;
    if (typeof sha !== 'string' || !/^[0-9a-f]{40,64}$/.test(sha) || /^0+$/.test(sha)) return null;
    try {
      git(directory, 'cat-file', '-e', `${sha}^{commit}`);
    } catch {
      git(directory, 'fetch', '--no-tags', '--depth=1', 'origin', sha);
      git(directory, 'cat-file', '-e', `${sha}^{commit}`);
    }
    return sha;
  } catch {
    return null;
  }
}

/**
 * The commit whose lockfile is the base: for a given ref, the merge base with
 * HEAD; with no ref, the commit the CI event names, compared as itself. Null
 * when there is none.
 */
function resolveBaseCommit(directory, baseRef) {
  try {
    if (!baseRef) return discoverBaseCommit(directory);
    return git(directory, 'merge-base', 'HEAD', baseRef).trim();
  } catch {
    return null;
  }
}

/**
 * What an npm lockfile locks, as `name -> Map(version -> [{ id, registry }])`.
 * Each record is one artifact: `id` is the integrity the lockfile records and
 * `registry` the origin it comes from; one version can hold several.
 */
function lockVersions(entries) {
  const versions = new Map();
  for (const { name, version, integrity, registry } of entries) {
    if (!versions.has(name)) versions.set(name, new Map());
    const byVersion = versions.get(name);
    if (!byVersion.has(version)) byVersion.set(version, []);
    byVersion.get(version).push({ id: integrity, registry });
  }
  return versions;
}

/** The npm lockfile at the base commit as `lockVersions` reads it, or null. */
function readBaseNpm(commit, options) {
  if (!commit) return null;
  try {
    const text = git(dirname(options.npmLockfile), 'show', `${commit}:./${basename(options.npmLockfile)}`);
    return lockVersions(parseNpmLockfile(text, options));
  } catch {
    return null;
  }
}

/** True when `records` holds the artifact `{ id, registry }`. */
function holdsArtifact(records, artifact) {
  return (records ?? []).some((record) => record.id === artifact.id && record.registry === artifact.registry);
}

/**
 * Decides whether an npm package inside the window is unchanged or a security
 * fix, judged inside one lockfile and its own base on the artifact's full
 * identity (name, version, registry origin and integrity). Returns
 * `{ unchanged: true }` when the base holds that same artifact, `{ replaced,
 * fixes }` (advisory id to the fixed version that closes the replaced
 * version's interval and covers the candidate) for a security fix, null when it
 * is neither, and `{ reason }` when the advisory source could not say.
 *
 * It is a security fix when, the replaced versions being the base's artifacts
 * of this package from the candidate's registry that the lockfile no longer
 * holds: the candidate has an integrity and a semver version; OSV has at least
 * one active advisory that names this package and contains a replaced version;
 * every such advisory settles as fixed (see judgeAdvisory); and OSV has no
 * active advisory for the candidate.
 */
async function judgeYoungEntry(entry, view, options, deadline) {
  const artifact = { id: entry.integrity, registry: entry.registry };
  if (!artifact.id) return null;
  if (holdsArtifact(view.base?.get(entry.name)?.get(entry.version), artifact)) return { unchanged: true };
  // Advisories are credited only for the registry they describe, decided
  // before OSV is asked.
  if (artifact.registry !== new URL(options.registry).origin) return null;
  if (parseSemver(entry.version) === null || !view.base) return null;
  const replaced = [];
  for (const [version, records] of view.base.get(entry.name) ?? []) {
    for (const record of records) {
      if (record.registry !== artifact.registry || version === entry.version) continue;
      if (holdsArtifact(view.current.get(entry.name)?.get(version), record)) continue;
      if (!replaced.includes(version)) replaced.push(version);
    }
  }
  if (replaced.length === 0 || replaced.some((version) => parseSemver(version) === null)) return null;
  try {
    const fixes = new Map();
    for (const version of replaced) {
      for (const record of await fetchAdvisories(entry, version, options, deadline, true)) {
        const verdict = judgeAdvisory(record, entry, version, entry.version);
        if (verdict.kind === 'unrelated') continue;
        if (verdict.kind === 'unproven') return null;
        fixes.set(record.id, verdict.fixed);
      }
    }
    if (fixes.size === 0) return null;
    if ((await fetchAdvisories(entry, entry.version, options, deadline, false)).length > 0) return null;
    return { replaced, fixes };
  } catch (cause) {
    return {
      reason: `the advisory source could not confirm a security fix: ${
        deadline.aborted ? 'the run passed its time bound' : describe(cause)
      }`,
    };
  }
}

function label(entry) {
  return entry.kind === 'maven'
    ? `${entry.group}:${entry.artifact}:${entry.version}`
    : `${entry.name}@${entry.version}`;
}

async function main() {
  const options = parseOptions(process.argv.slice(2));
  const maven = new Map();
  readMavenClosure(options.closure, maven);
  readMavenPlugins(options.plugins, maven);
  const entries = [...maven.values(), ...readNpmLockfile(options.npmLockfile, options)];
  if (options.days === 0) {
    console.log('Dependency quarantine window is 0 days; nothing to check.');
    return;
  }
  const overall = new AbortController();
  const timer = setTimeout(() => overall.abort(new Error('overall time limit reached')), options.overallMs);
  timer.unref();

  const cutoff = Date.now() - options.days * MS_PER_DAY;
  const npmCache = new Map();
  const published = new Map();
  let next = 0;
  const worker = async () => {
    while (next < entries.length) {
      const entry = entries[next++];
      try {
        published.set(
          entry,
          entry.kind === 'maven'
            ? await mavenPublishTime(entry, options, overall.signal)
            : await npmPublishTime(entry, options, overall.signal, npmCache),
        );
      } catch (error) {
        console.error(describe(error));
      }
    }
  };
  await Promise.all(Array.from({ length: Math.min(LOOKUP_CONCURRENCY, entries.length) }, worker));
  clearTimeout(timer);

  const violations = [];
  const unconfirmed = [];
  const young = [];
  for (const entry of entries) {
    const time = published.get(entry) ?? null;
    if (time === null) {
      unconfirmed.push(entry);
    } else if (time > cutoff) {
      young.push({
        entry,
        published: new Date(time).toISOString(),
        clears: new Date(time + options.days * MS_PER_DAY).toISOString(),
      });
    }
  }

  // Only npm packages have a lockfile, and so a base, to compare against. A
  // Maven artifact has none: inside the window it is refused. See the header.
  const fixUnconfirmed = [];
  let securityFixes = 0;
  let alreadyLocked = 0;
  const youngNpm = young.filter(({ entry }) => entry.kind === 'npm');
  const view = { current: lockVersions(entries.filter((entry) => entry.kind === 'npm')), base: null };
  if (youngNpm.length > 0) {
    view.base = readBaseNpm(resolveBaseCommit(dirname(options.npmLockfile), options.baseRef), options);
    if (view.base === null) {
      console.error(
        'Dependency quarantine: the base lockfile could not be read, so no security fix or unchanged version is admitted.',
      );
    }
  }
  for (const violation of young) {
    const { entry } = violation;
    const verdict = entry.kind === 'npm' ? await judgeYoungEntry(entry, view, options, overall.signal) : null;
    if (verdict === null) {
      violations.push(violation);
    } else if (verdict.reason !== undefined) {
      fixUnconfirmed.push({ entry, reason: verdict.reason });
    } else if (verdict.unchanged) {
      alreadyLocked += 1;
    } else {
      securityFixes += 1;
      console.log(
        `Dependency quarantine security fix: ${label(entry)} replaces ${verdict.replaced.join(', ')}; ` +
          `${[...verdict.fixes].map(([id, fixed]) => `${id} fixed in ${fixed}`).join(', ')}.`,
      );
    }
  }

  for (const entry of unconfirmed) {
    console.error(`Dependency quarantine: no confirmed publish date for ${label(entry)}.`);
  }
  if (violations.length > 0) {
    console.error(
      `Dependency quarantine: ${violations.length} third-party artifact(s) were published less than ${options.days} day(s) ago.`,
    );
    for (const { entry, published: at, clears } of violations) {
      console.error(`  ${label(entry)} published ${at}, clears ${clears}`);
    }
    console.error('Wait out the window, or pin an older version, before taking these in.');
  }
  for (const { entry, reason } of fixUnconfirmed) {
    console.error(`Dependency quarantine: ${label(entry)}: ${reason}`);
  }
  if (unconfirmed.length > 0 || fixUnconfirmed.length > 0 || violations.length > 0) {
    process.exitCode = 1;
    return;
  }
  const admitted =
    securityFixes > 0 || alreadyLocked > 0
      ? `: ${securityFixes} security fix(es) and ${alreadyLocked} already locked unchanged on the base, the rest older than ${options.days} day(s)`
      : ` are all older than ${options.days} day(s)`;
  console.log(`Dependency quarantine passed: ${entries.length} third-party artifact(s)${admitted}.`);
}

main().catch((error) => {
  console.error(describe(error));
  process.exitCode = 1;
});
