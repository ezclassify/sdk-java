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
 * The gate judges what a change brings into the tree. A package inside the
 * window that the base already holds, at the same version, is not entering in
 * this change and is admitted without a query. For npm "holds" means the base
 * lockfile has the same version with the same integrity. For Maven, whose
 * published versions are immutable, it means a base pom.xml declares the same
 * groupId:artifactId at the same version.
 *
 * A package inside the window is otherwise admitted when it is a security fix
 * for the version it replaces: the version the base declares for that package,
 * which for npm is the one the same lockfile locks and for Maven is the one
 * the base commit's pom.xml files pin. OSV is asked about the replaced versions
 * and the new one (ecosystems `npm` and `Maven`; Maven names are
 * `groupId:artifactId`); the new version is admitted when the old ones carry at
 * least one advisory between them and it carries none. Withdrawn advisories are
 * ignored, and OSV is asked only about packages inside the window. A new
 * package, an unreadable base, a missing base or an advisory source that cannot
 * answer leaves the package refused, and a missing base is reported in one
 * line.
 *
 * The Maven base is read from every pom.xml at the base commit: the direct
 * dependencies and plugins declared there, plugin dependencies, and the
 * dependencyManagement and pluginManagement sections, with `${property}`
 * versions resolved from the `<properties>` of those poms. A transitive
 * artifact no pom declares has no base entry and stays refused inside the
 * window. Not covered: profiles are skipped, so a version a profile declares or
 * overrides is not a base entry; imported BOMs, parent poms outside the
 * repository and version ranges are not resolved, and a declaration whose
 * version cannot be resolved from those poms is ignored.
 *
 * With no base ref given, the gate finds its base from the GitHub Actions
 * environment. A pull request run fetches the tip of the branch
 * `GITHUB_BASE_REF` names; a push run takes `before` from the event file at
 * `GITHUB_EVENT_PATH` (an all-zero sha, a new branch, names no base) and
 * fetches that commit when the checkout lacks it. Each fetch is `git fetch
 * --no-tags --depth=1 origin` for that one ref or commit. A shallow clone
 * cannot compute a merge base, so a discovered base is compared as its own tip.
 * A given base ref keeps the merge base and falls back to the ref's tip when
 * history cannot produce one.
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
 * _REGISTRY, _FIRST_PARTY_REGISTRIES, _BASE_REF (the pull request's base commit;
 * BASE_SHA is used when it is absent), _ADVISORY_API (the OSV endpoint),
 * _OVERALL_TIMEOUT_MS and _RETRY_DELAY_MS.
 */
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { basename, dirname, resolve } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';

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

/** Third-party npm packages a lockfile would install, one entry per name@version. */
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
    found.set(`${name}@${entry.version}`, {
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

/** The name a base lists a package under: `groupId:artifactId` for Maven. */
const packageName = (entry) => (entry.kind === 'maven' ? `${entry.group}:${entry.artifact}` : entry.name);

/**
 * Ids of the advisories OSV records against one exact npm version, withdrawn
 * ones left out. An answer that is not the documented shape throws, so a broken
 * source can never read as "no advisories".
 */
async function advisoryIds(entry, version, options, deadline) {
  const what = `advisories for ${packageName(entry)}@${version}`;
  const ids = new Set();
  let pageToken;
  for (let page = 0; page < MAX_ADVISORY_PAGES; page += 1) {
    const response = await request(
      `${options.advisoryApi}/v1/query`,
      {
        method: 'POST',
        accept: 'application/json',
        source: 'advisory source',
        purpose: 'a security fix',
        body: {
          version,
          package: { name: packageName(entry), ecosystem: entry.kind === 'maven' ? 'Maven' : 'npm' },
          ...(pageToken === undefined ? {} : { page_token: pageToken }),
        },
      },
      options,
      deadline,
      what,
    );
    let document;
    try {
      document = await response.json();
    } catch {
      throw new Error(`The advisory source sent unreadable JSON for ${what}.`);
    }
    const vulns = document?.vulns ?? [];
    if (document === null || typeof document !== 'object' || !Array.isArray(vulns)) {
      throw new Error(`The advisory source sent a malformed answer for ${what}.`);
    }
    for (const vuln of vulns) {
      if (typeof vuln?.id !== 'string') {
        throw new Error(`The advisory source sent an advisory without an id for ${what}.`);
      }
      if (vuln.withdrawn === undefined) ids.add(vuln.id);
    }
    pageToken = document.next_page_token;
    if (typeof pageToken !== 'string' || pageToken === '') return ids;
  }
  throw new Error(`The advisory source sent more than ${MAX_ADVISORY_PAGES} pages for ${what}.`);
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
 * The commit this run is compared against when no base was given, found from
 * the GitHub Actions environment, or null. A pull request run names its target
 * branch in `GITHUB_BASE_REF`; a push run carries the previous tip as `before`
 * in the event file, which is all zeros for a new branch. The default shallow
 * checkout holds neither commit, so it is fetched alone, at depth 1.
 */
function discoverBaseCommit(directory) {
  try {
    const branch = process.env.GITHUB_BASE_REF;
    if (branch) {
      git(directory, 'fetch', '--no-tags', '--depth=1', 'origin', branch);
      return git(directory, 'rev-parse', 'FETCH_HEAD^{commit}').trim();
    }
    const eventPath = process.env.GITHUB_EVENT_PATH;
    if (!eventPath) return null;
    const before = JSON.parse(readFileSync(eventPath, 'utf8'))?.before;
    if (typeof before !== 'string' || !/^[0-9a-f]{40,64}$/.test(before)) return null;
    if (/^0+$/.test(before)) return null;
    try {
      git(directory, 'cat-file', '-e', `${before}^{commit}`);
    } catch {
      git(directory, 'fetch', '--no-tags', '--depth=1', 'origin', before);
    }
    return before;
  } catch {
    return null;
  }
}

/**
 * The commit whose files are the base: for a given ref, the merge base with
 * HEAD, or the ref's own tip when a shallow history has no merge base; with no
 * ref, whatever `discoverBaseCommit` finds, compared as its tip because a
 * shallow clone cannot compute a merge base. Null when there is none.
 */
function resolveBaseCommit(directory, baseRef) {
  try {
    if (!baseRef) return discoverBaseCommit(directory);
    try {
      return git(directory, 'merge-base', 'HEAD', baseRef).trim();
    } catch {
      return git(directory, 'rev-parse', `${baseRef}^{commit}`).trim();
    }
  } catch {
    return null;
  }
}

const addBase = (versions, name, version, id) => {
  if (!versions.has(name)) versions.set(name, new Map());
  versions.get(name).set(version, id);
};

/**
 * The npm lockfile at the base commit, as `name -> Map(version -> integrity)`,
 * or null when it cannot be read there.
 */
function readBaseNpm(commit, options) {
  if (!commit) return null;
  try {
    const versions = new Map();
    const text = git(dirname(options.npmLockfile), 'show', `${commit}:./${basename(options.npmLockfile)}`);
    for (const entry of parseNpmLockfile(text, options)) addBase(versions, entry.name, entry.version, entry.integrity ?? null);
    return versions;
  } catch {
    return null;
  }
}

const withoutBlocks = (text, ...tags) =>
  tags.reduce((rest, tag) => rest.replace(new RegExp(`<${tag}>[\\s\\S]*?</${tag}>`, 'g'), ''), text);
const tagValue = (text, tag) => new RegExp(`<${tag}>\\s*([^<]*?)\\s*</${tag}>`).exec(text)?.[1];

/**
 * Versions the pom.xml files at the base commit declare, as
 * `groupId:artifactId -> Map(version -> null)`, or null when the poms cannot be
 * read there. See the header for what is and is not covered.
 */
function readBaseMaven(commit, options) {
  if (!commit) return null;
  try {
    const directory = dirname(options.npmLockfile);
    const poms = git(directory, 'ls-tree', '-r', '--full-tree', '--name-only', commit)
      .split('\n')
      .filter((file) => /(^|\/)pom\.xml$/.test(file) && !file.includes('node_modules/'))
      .map((file) => withoutBlocks(git(directory, 'show', `${commit}:${file}`).replace(/<!--[\s\S]*?-->/g, ''), 'profiles'));
    if (poms.length === 0) return null;
    const properties = new Map();
    for (const pom of poms) {
      const block = /<properties>([\s\S]*?)<\/properties>/.exec(pom)?.[1] ?? '';
      for (const match of block.matchAll(/<([\w.-]+)>\s*([^<]*?)\s*<\/\1>/g)) properties.set(match[1], match[2]);
    }
    const resolve = (version) => {
      const match = /^\$\{([\w.-]+)\}$/.exec(version ?? '');
      return match ? properties.get(match[1]) : version;
    };
    const versions = new Map();
    const declare = (block, defaultGroup) => {
      const group = tagValue(block, 'groupId') ?? defaultGroup;
      const artifact = tagValue(block, 'artifactId');
      const version = resolve(tagValue(block, 'version'));
      if (group && artifact && version && !version.includes('${')) addBase(versions, `${group}:${artifact}`, version, null);
    };
    for (const pom of poms) {
      for (const match of pom.matchAll(/<plugin>([\s\S]*?)<\/plugin>/g)) {
        declare(withoutBlocks(match[1], 'dependencies', 'executions', 'configuration'), 'org.apache.maven.plugins');
      }
      for (const match of pom.matchAll(/<dependency>([\s\S]*?)<\/dependency>/g)) {
        declare(withoutBlocks(match[1], 'exclusions'));
      }
    }
    return versions;
  } catch {
    return null;
  }
}

/**
 * Decides whether a young package is a security fix. Returns
 * `{ replaced, cleared }` when it is, null when it is not, and `{ reason }` when
 * the advisory source could not say.
 */
async function findSecurityFix(entry, current, base, options, deadline) {
  const name = packageName(entry);
  const replaced = [...(base?.get(name)?.keys() ?? [])].filter((version) => !current.get(name)?.has(version));
  if (replaced.length === 0) return null;
  try {
    const cleared = new Set();
    for (const version of replaced) {
      for (const id of await advisoryIds(entry, version, options, deadline)) cleared.add(id);
    }
    if (cleared.size === 0) return null;
    if ((await advisoryIds(entry, entry.version, options, deadline)).size > 0) return null;
    return { replaced, cleared: [...cleared].sort() };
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

  // Both kinds are compared with what the base declares: npm through its
  // lockfile, Maven through the poms. See the header.
  const fixUnconfirmed = [];
  let securityFixes = 0;
  let alreadyLocked = 0;
  const baseCommit = young.length > 0 ? resolveBaseCommit(dirname(options.npmLockfile), options.baseRef) : null;
  const bases = {
    npm: young.some(({ entry }) => entry.kind === 'npm') ? readBaseNpm(baseCommit, options) : null,
    maven: young.some(({ entry }) => entry.kind === 'maven') ? readBaseMaven(baseCommit, options) : null,
  };
  if (Object.keys(bases).some((kind) => bases[kind] === null && young.some(({ entry }) => entry.kind === kind))) {
    console.error(
      'Dependency quarantine: the base could not be read, so no security fix or unchanged version is admitted.',
    );
  }
  const current = { npm: new Map(), maven: new Map() };
  for (const entry of entries) {
    const versions = current[entry.kind];
    const name = packageName(entry);
    if (!versions.has(name)) versions.set(name, new Set());
    versions.get(name).add(entry.version);
  }
  for (const violation of young) {
    const { entry } = violation;
    const base = bases[entry.kind];
    const locked = base?.get(packageName(entry))?.get(entry.version);
    // npm needs the same integrity too; a Maven version is immutable.
    if (entry.kind === 'maven' ? locked !== undefined : locked != null && locked === entry.integrity) {
      alreadyLocked += 1;
      continue;
    }
    const fix = await findSecurityFix(entry, current[entry.kind], base, options, overall.signal);
    if (fix === null) {
      violations.push(violation);
    } else if (fix.reason !== undefined) {
      fixUnconfirmed.push({ entry, reason: fix.reason });
    } else {
      securityFixes += 1;
      console.log(
        `Dependency quarantine security fix: ${label(entry)} replaces ${fix.replaced.join(', ')} and clears ${fix.cleared.join(', ')}.`,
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
