// Contract tests for check-dependency-age.mjs. A local HTTP server stands in for
// Maven Central's repository, the npm registry and the OSV advisory API, so
// nothing here reaches the network.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import fs from 'node:fs';
import { createServer } from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { after, before, describe, test } from 'node:test';
import { fileURLToPath } from 'node:url';

import { compareSemver, parseSemver } from './semver.mjs';

const script = path.join(path.dirname(fileURLToPath(import.meta.url)), 'check-dependency-age.mjs');
const DAY = 86_400_000;
const daysAgo = (days) => Date.now() - days * DAY;

// Publish times the stand-in serves, by Maven "group:artifact:version" and by npm package.
const mavenTimes = { 'org.example:plugin-old:1.0': daysAgo(90) };
const npmTimes = {};
// Advisory records the stand-in answers with, by "ecosystem:name@version". A package name
// starting `down-` answers 500; other prefixes answer a wrong shape (see the handler).
const advisories = {};
// OSV record endpoint stand-in: advisory id to its full record.
const records = {};
// Package names OSV was asked about, to prove it was not asked.
const advisoryQueries = [];
// Requests the stand-in has seen, by Maven "group:artifact:version".
const mavenRequests = {};
let server;
let base;

before(async () => {
  server = createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    if (req.method === 'GET' && url.pathname.startsWith('/v1/vulns/')) {
      const record = records[decodeURIComponent(url.pathname.slice('/v1/vulns/'.length))];
      res.writeHead(record ? 200 : 404, { 'content-type': 'application/json' }).end(JSON.stringify(record ?? {}));
      return;
    }
    if (req.method === 'POST' && url.pathname === '/v1/query') {
      let text = '';
      req.on('data', (chunk) => (text += chunk));
      req.on('end', () => {
        const { version, package: pkg } = JSON.parse(text);
        advisoryQueries.push(pkg.name);
        const answer = (body) => {
          res.writeHead(200, { 'content-type': 'application/json' });
          res.end(JSON.stringify(body));
        };
        if (pkg.name.startsWith('down-')) return void res.writeHead(500).end('{}');
        if (pkg.name.startsWith('garbled-')) return answer({ vulns: 'none' });
        if (pkg.name.startsWith('array-')) return answer([]);
        if (pkg.name.startsWith('badvulns-')) return answer({ vulns: [1] });
        if (pkg.name.startsWith('badtoken-')) return answer({ vulns: [], next_page_token: 5 });
        if (pkg.name.startsWith('emptytoken-')) return answer({ vulns: [], next_page_token: '' });
        if (pkg.name.startsWith('endless-')) return answer({ vulns: [], next_page_token: 'more' });
        const found = advisories[`${pkg.ecosystem}:${pkg.name}@${version}`] ?? [];
        // An id-only answer must be completed from the record endpoint.
        answer({ vulns: pkg.name.startsWith('idonly-') ? found.map(({ id }) => ({ id })) : found });
      });
      return;
    }
    if (url.pathname.startsWith('/maven2/')) {
      // Repository layout: /maven2/<group path>/<artifact>/<version>/<artifact>-<version>.pom
      const segments = url.pathname.slice('/maven2/'.length).split('/');
      const [artifact, version] = segments.slice(-3, -1);
      const key = `${segments.slice(0, -3).join('.')}:${artifact}:${version}`;
      mavenRequests[key] = (mavenRequests[key] ?? 0) + 1;
      if (req.method !== 'HEAD' || !url.pathname.endsWith(`/${artifact}-${version}.pom`)) {
        res.writeHead(405).end();
        return;
      }
      if (artifact.startsWith('stalled-')) return; // accepts the request and never answers
      if (artifact.startsWith('flaky-') && mavenRequests[key] === 1) {
        res.writeHead(503).end();
        return;
      }
      if (artifact.startsWith('undated-')) {
        res.writeHead(200).end();
        return;
      }
      const timestamp = mavenTimes[key];
      if (timestamp === undefined) {
        res.writeHead(404).end();
        return;
      }
      res.writeHead(200, { 'last-modified': new Date(timestamp).toUTCString() }).end();
      return;
    }
    const name = decodeURIComponent(url.pathname.slice(1));
    if (name === 'broken') {
      res.writeHead(500).end();
      return;
    }
    const time = npmTimes[name];
    if (!time) {
      res.writeHead(404).end('{}');
      return;
    }
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ name, time }));
  });
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  base = `http://127.0.0.1:${server.address().port}`;
});

after(() => new Promise((done) => server.close(done)));

function fixture(name, text) {
  const file = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'java-age-')), name);
  fs.writeFileSync(file, text);
  return file;
}

// The license-maven-plugin aggregate report.
function closureFile(coords) {
  const lines = coords.map((c) => `     (Apache-2.0) Example (${c} - https://example.invalid)`);
  return fixture('dependencies.txt', `\nLists of 1 third-party dependencies.\n${lines.join('\n')}\n`);
}

// The maven-dependency-plugin resolve-plugins listing: each plugin, then its own artifacts.
function pluginsFile(plugins) {
  const lines = Object.entries(plugins).flatMap(([plugin, deps]) => [`   ${plugin}`, ...deps.map((d) => `      ${d}`)]);
  return fixture('plugins.txt', `\nThe following plugins have been resolved:\n${lines.join('\n')}\n\n`);
}

function lockfile(packages = {}) {
  return fixture(
    'package-lock.json',
    JSON.stringify({ lockfileVersion: 3, packages: { '': { name: 'tools' }, ...packages } }),
  );
}

function run(
  coords,
  { npm = lockfile(), plugins = { 'org.example:plugin-old:jar:1.0': [] }, env = {}, args = [] } = {},
) {
  return new Promise((resolve) => {
    const child = spawn(process.execPath, [script, ...args], {
      env: {
        ...process.env,
        EZCLASSIFY_DEPENDENCY_AGE_CLOSURE: closureFile(coords),
        EZCLASSIFY_DEPENDENCY_AGE_PLUGINS: pluginsFile(plugins),
        EZCLASSIFY_DEPENDENCY_AGE_NPM_LOCKFILE: npm,
        EZCLASSIFY_DEPENDENCY_AGE_CENTRAL: `${base}/maven2`,
        EZCLASSIFY_DEPENDENCY_AGE_REGISTRY: base,
        EZCLASSIFY_DEPENDENCY_AGE_RETRY_DELAY_MS: '0',
        EZCLASSIFY_DEPENDENCY_AGE_ADVISORY_API: base,
        EZCLASSIFY_DEPENDENCY_AGE_BASE_REF: '',
        BASE_SHA: '',
        GITHUB_BASE_REF: '',
        GITHUB_EVENT_PATH: '',
        ...env,
      },
    });
    let output = '';
    child.stdout.on('data', (d) => (output += d));
    child.stderr.on('data', (d) => (output += d));
    child.on('close', (status) => resolve({ status, output }));
  });
}

test('refuses a Maven artifact published inside the window and says when it clears', async () => {
  mavenTimes['org.example:fresh:1.0'] = daysAgo(2);
  const { status, output } = await run(['org.example:fresh:1.0']);
  assert.equal(status, 1);
  assert.match(output, /org\.example:fresh:1\.0 published .*, clears \d{4}-/);
});

test('passes a Maven artifact published before the window', async () => {
  mavenTimes['org.example:old:2.0'] = daysAgo(30);
  const { status, output } = await run(['org.example:old:2.0']);
  assert.equal(status, 0, output);
  assert.match(output, /passed: 2 third-party/);
});

test('the window length is configurable', async () => {
  mavenTimes['org.example:mid:1.0'] = daysAgo(10);
  assert.equal((await run(['org.example:mid:1.0'])).status, 0);
  assert.equal((await run(['org.example:mid:1.0'], { env: { EZCLASSIFY_DEPENDENCY_AGE_DAYS: '14' } })).status, 1);
});

test('exempts first-party Maven groups without asking the registry', async () => {
  mavenTimes['org.example:old:2.0'] = daysAgo(30);
  const { status, output } = await run(['com.ezclassify:ezclassify-rest-client:1.0.0', 'org.example:old:2.0'], {
    plugins: { 'org.example:plugin-old:jar:1.0': ['com.ezclassify.tools:helper:jar:0.1'] },
  });
  assert.equal(status, 0, output);
  assert.match(output, /passed: 2 third-party/);
  assert.equal(mavenRequests['com.ezclassify:ezclassify-rest-client:1.0.0'], undefined);
  assert.equal(mavenRequests['com.ezclassify.tools:helper:0.1'], undefined);
});

test('refuses an npm package published inside the window and passes an old one', async () => {
  npmTimes.freshpkg = { '1.0.0': new Date(daysAgo(1)).toISOString() };
  npmTimes.oldpkg = { '1.0.0': new Date(daysAgo(60)).toISOString() };
  mavenTimes['org.example:old:2.0'] = daysAgo(30);
  const fresh = lockfile({ 'node_modules/freshpkg': { version: '1.0.0' } });
  const old = lockfile({ 'node_modules/oldpkg': { version: '1.0.0' } });
  const refused = await run(['org.example:old:2.0'], { npm: fresh });
  assert.equal(refused.status, 1);
  assert.match(refused.output, /freshpkg@1\.0\.0 published/);
  assert.equal((await run(['org.example:old:2.0'], { npm: old })).status, 0);
});

test('exempts first-party npm packages but not a same-named package from another registry', async () => {
  npmTimes['@ezclassify/thing'] = { '1.0.0': new Date(daysAgo(1)).toISOString() };
  mavenTimes['org.example:old:2.0'] = daysAgo(30);
  const exempt = lockfile({ 'node_modules/@ezclassify/thing': { version: '1.0.0' } });
  assert.equal((await run(['org.example:old:2.0'], { npm: exempt })).status, 0);
  const elsewhere = lockfile({
    'node_modules/@ezclassify/thing': { version: '1.0.0', resolved: `${base}/@ezclassify/thing/-/thing-1.0.0.tgz` },
  });
  assert.equal((await run(['org.example:old:2.0'], { npm: elsewhere })).status, 1);
});

test('fails closed when Central does not have the version, without retrying the answer', async () => {
  const { status, output } = await run(['org.example:unknown:9.9']);
  assert.equal(status, 1);
  assert.match(output, /no confirmed publish date for org\.example:unknown:9\.9/);
  assert.equal(mavenRequests['org.example:unknown:9.9'], 1);
});

test('fails closed when Central serves the pom without a publish time', async () => {
  const { status, output } = await run(['org.example:undated-a:1.0']);
  assert.equal(status, 1);
  assert.match(output, /no confirmed publish date for org\.example:undated-a:1\.0/);
});

test('retries a lookup that fails transiently and then uses the answer', async () => {
  mavenTimes['org.example:flaky-a:1.0'] = daysAgo(30);
  const { status, output } = await run(['org.example:flaky-a:1.0']);
  assert.equal(status, 0, output);
  assert.equal(mavenRequests['org.example:flaky-a:1.0'], 2);
});

test('refuses a build plugin dependency published inside the window', async () => {
  mavenTimes['org.example:old:2.0'] = daysAgo(30);
  mavenTimes['org.example:plugin-dep:3.1'] = daysAgo(1);
  const { status, output } = await run(['org.example:old:2.0'], {
    plugins: { 'org.example:plugin-old:jar:1.0': ['org.example:plugin-old:jar:1.0', 'org.example:plugin-dep:jar:runtime:3.1'] },
  });
  assert.equal(status, 1);
  assert.match(output, /org\.example:plugin-dep:3\.1 published .*, clears/);
});

test('refuses to pass when the plugin listing names no plugins', async () => {
  mavenTimes['org.example:old:2.0'] = daysAgo(30);
  const { status, output } = await run(['org.example:old:2.0'], { plugins: {} });
  assert.equal(status, 1);
  assert.match(output, /Parsed no plugins/);
});

test('fails closed when the npm registry cannot be read', async () => {
  mavenTimes['org.example:old:2.0'] = daysAgo(30);
  const broken = lockfile({ 'node_modules/broken': { version: '1.0.0' } });
  const { status, output } = await run(['org.example:old:2.0'], { npm: broken });
  assert.equal(status, 1);
  assert.match(output, /no confirmed publish date for broken@1\.0\.0/);
});

test('fails closed when the registry is unreachable', async () => {
  const { status } = await run(['org.example:old:2.0'], { env: { EZCLASSIFY_DEPENDENCY_AGE_CENTRAL: 'http://127.0.0.1:1' } });
  assert.equal(status, 1);
});

test('the overall bound ends a registry that never answers and fails the run', async () => {
  const { status, output } = await run(['org.example:stalled-a:1.0'], {
    env: { EZCLASSIFY_DEPENDENCY_AGE_OVERALL_TIMEOUT_MS: '300' },
  });
  assert.equal(status, 1);
  assert.match(output, /no confirmed publish date for org\.example:stalled-a:1\.0/);
});

test('refuses to pass when the closure report lists no third-party artifacts', async () => {
  const { status, output } = await run([]);
  assert.equal(status, 1);
  assert.match(output, /Parsed no third-party artifacts/);
});

describe('security fixes and unchanged versions inside the window', () => {
  const CLEAN = [];
  const lockText = (packages) =>
    JSON.stringify({ lockfileVersion: 3, packages: { '': { name: 'tools' }, ...packages } });
  const entry = (name, version, integrity = 'sha512-aaa', origin = base) => ({
    [`node_modules/${name}`]: { version, integrity, resolved: `${origin}/${name}/-/${name}-${version}.tgz` },
  });

  // A throwaway repository whose first commit locks `baseText` and whose second locks
  // `headText`. The gate's base ref is HEAD~1; a null text leaves the file out of that commit.
  function repository(baseText, headText) {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'java-age-git-'));
    const git = (...args) =>
      execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.test', '-C', dir, ...args], { stdio: 'ignore' });
    git('init', '-q');
    for (const text of [baseText, headText]) {
      if (text !== null) fs.writeFileSync(path.join(dir, 'package-lock.json'), text);
      git('add', '-A');
      git('commit', '-q', '--allow-empty', '-m', 'lock');
    }
    return path.join(dir, 'package-lock.json');
  }

  /** An OSV record: `name` is affected over the range `events`. */
  const osv = (id, name, events, { type = 'SEMVER', ecosystem = 'npm', affected = {}, extra = {} } = {}) => ({
    id,
    affected: [{ package: { name, ecosystem }, ranges: [{ type, events }], ...affected }],
    ...extra,
  });
  const upTo = (fixed) => [{ introduced: '0' }, { fixed }];

  const gate = (npm, env = {}) =>
    run(['org.example:old:2.0'], { npm, env: { EZCLASSIFY_DEPENDENCY_AGE_BASE_REF: 'HEAD~1', ...env } });

  /** One package locked at 1.0.0 on the base and at `candidate` on the head, with `found` advisories on 1.0.0. */
  function fixScenario(name, found, candidateAdvisories = CLEAN, candidate = '1.0.1', env = {}) {
    mavenTimes['org.example:old:2.0'] = daysAgo(30);
    npmTimes[name] = { '1.0.0': new Date(daysAgo(90)).toISOString(), [candidate]: new Date(daysAgo(1)).toISOString() };
    advisories[`npm:${name}@1.0.0`] = found;
    advisories[`npm:${name}@${candidate}`] = candidateAdvisories;
    for (const record of found) records[record.id] = record;
    return gate(repository(lockText(entry(name, '1.0.0', 'sha512-aa')), lockText(entry(name, candidate, 'sha512-bb'))), env);
  }
  /** The advisory is served id-only and its detailed record is `detail`. */
  function detailScenario(name, id, detail) {
    records[id] = detail;
    const result = fixScenario(`idonly-${name}`, [{ id }]);
    records[id] = detail;
    return result;
  }
  const refusedWithoutFix = (result) => {
    assert.equal(result.status, 1, result.output);
    assert.doesNotMatch(result.output, /security fix:/);
    assert.match(result.output, /published/);
  };

  test('admits a young version that advisory fix metadata puts outside the affected range', async () => {
    const { status, output } = await fixScenario('fix-pkg', [
      osv('GHSA-aaaa-bbbb-cccc', 'fix-pkg', [{ introduced: '1.0.0' }, { fixed: '1.0.1' }]),
      osv('GHSA-dddd-eeee-ffff', 'fix-pkg', upTo('1.0.0-rc.1').concat([{ introduced: '1.0.0-rc.2' }, { fixed: '1.0.1' }])),
    ]);
    assert.equal(status, 0, output);
    assert.match(output, /security fix: fix-pkg@1\.0\.1 replaces 1\.0\.0; GHSA-aaaa-bbbb-cccc fixed in 1\.0\.1, GHSA-dddd-eeee-ffff fixed in 1\.0\.1\./);
    assert.match(output, /passed: 3 third-party artifact\(s\): 1 security fix\(es\) and 0 already locked/);
  });

  test('completes an id-only advisory answer from the record endpoint', async () => {
    const { status, output } = await fixScenario('idonly-pkg', [osv('GHSA-1111-aaaa-bbbb', 'idonly-pkg', upTo('1.0.1'))]);
    assert.equal(status, 0, output);
  });

  test('refuses a young version when the version it replaces has no advisory', async () => {
    refusedWithoutFix(await fixScenario('clean-pkg', CLEAN));
  });

  test('refuses when the advisory has no fixed event', async () => {
    refusedWithoutFix(await fixScenario('nofix-pkg', [osv('GHSA-2222-aaaa-bbbb', 'nofix-pkg', [{ introduced: '0' }])]));
  });

  test('refuses when the fixed version is above the candidate', async () => {
    refusedWithoutFix(await fixScenario('late-pkg', [osv('GHSA-3333-aaaa-bbbb', 'late-pkg', upTo('1.0.2'))]));
  });

  test('refuses when the candidate falls in a later affected interval', async () => {
    const events = [{ introduced: '0' }, { fixed: '1.0.0-rc.9' }, { introduced: '1.0.1' }, { fixed: '1.0.5' }];
    refusedWithoutFix(await fixScenario('again-pkg', [osv('GHSA-4444-aaaa-bbbb', 'again-pkg', events)]));
  });

  test('refuses when the advisory names another package or ecosystem', async () => {
    refusedWithoutFix(await fixScenario('other-pkg', [osv('GHSA-5555-aaaa-bbbb', 'someone-else', upTo('1.0.1'))]));
    refusedWithoutFix(await fixScenario('eco-pkg', [osv('GHSA-6666-aaaa-bbbb', 'eco-pkg', upTo('1.0.1'), { ecosystem: 'PyPI' })]));
  });

  test('refuses when the replaced version is not in the affected range', async () => {
    refusedWithoutFix(await fixScenario('outside-pkg', [
      osv('GHSA-7777-aaaa-bbbb', 'outside-pkg', [{ introduced: '1.0.5' }, { fixed: '1.0.9' }]),
    ]));
  });

  test('refuses a last_affected, limit, GIT or versions-only entry as fix evidence', async () => {
    refusedWithoutFix(await fixScenario('last-pkg', [osv('GHSA-8888-aaaa-bbbb', 'last-pkg', [{ introduced: '0' }, { last_affected: '1.0.0' }])]));
    refusedWithoutFix(await fixScenario('limit-pkg', [osv('GHSA-9999-aaaa-bbbb', 'limit-pkg', [{ introduced: '0' }, { fixed: '1.0.1' }, { limit: '1.0.9' }])]));
    refusedWithoutFix(await fixScenario('git-pkg', [osv('GHSA-aaaa-1111-bbbb', 'git-pkg', upTo('abcdef'), { type: 'GIT', affected: { versions: ['1.0.0'] } })]));
    refusedWithoutFix(await fixScenario('list-pkg', [{
      id: 'GHSA-aaaa-2222-bbbb',
      affected: [{ package: { name: 'list-pkg', ecosystem: 'npm' }, versions: ['1.0.0'] }],
    }]));
  });

  test('skips a GIT range and judges the SEMVER range beside it', async () => {
    const record = osv('GHSA-aaaa-0000-bbbb', 'gitside-pkg', upTo('1.0.1'));
    record.affected[0].ranges.push({ type: 'GIT', repo: 'https://example.test/r', events: [{ introduced: '0' }, { fixed: 'abcdef' }] });
    const { status, output } = await fixScenario('gitside-pkg', [record]);
    assert.equal(status, 0, output);
    assert.match(output, /GHSA-aaaa-0000-bbbb fixed in 1\.0\.1/);
  });

  test('leaves a queried package with unresolved GIT-only evidence under the window', async () => {
    const gitOnly = (name, id, affected = {}) => ({
      id,
      affected: [{
        package: { name, ecosystem: 'npm' },
        ranges: [{ type: 'GIT', repo: 'https://example.test/r.git', events: [{ introduced: '0' }, { fixed: 'abcdef0' }] }],
        ...affected,
      }],
    });
    refusedWithoutFix(await fixScenario('gitonly-pkg', [gitOnly('gitonly-pkg', 'GHSA-ffff-0001-aaaa')]));
    // Even beside an advisory that proves a fix, an unresolved one for this package keeps the window.
    refusedWithoutFix(await fixScenario('gitmix-pkg', [
      osv('GHSA-ffff-0002-aaaa', 'gitmix-pkg', upTo('1.0.1')),
      gitOnly('gitmix-pkg', 'GHSA-ffff-0003-aaaa'),
    ]));
    // A GIT-only entry whose list omits the replaced version does not apply, so a second
    // advisory with explicit fixed-release evidence still admits the package.
    const beside = await fixScenario('gitlist-pkg', [
      gitOnly('gitlist-pkg', 'GHSA-ffff-0004-aaaa', { versions: ['0.9.0'] }),
      osv('GHSA-ffff-0005-aaaa', 'gitlist-pkg', upTo('1.0.1')),
    ]);
    assert.equal(beside.status, 0, beside.output);
    // The list names the replaced version, so it applies with no fix evidence.
    refusedWithoutFix(await fixScenario('gitlisted-pkg', [gitOnly('gitlisted-pkg', 'GHSA-ffff-0006-aaaa', { versions: ['1.0.0'] })]));
  });

  test('lets a package-less or other-package supplemental GIT entry coexist with fixed-release evidence', async () => {
    const record = osv('GHSA-ffff-0007-aaaa', 'supplement-pkg', upTo('1.0.1'));
    record.affected.push({ ranges: [{ type: 'GIT', repo: 'https://example.test/r.git', events: [{ introduced: '0' }] }] });
    record.affected.push({ package: { name: 'someone-else', ecosystem: 'npm' }, ranges: [{ type: 'GIT', events: [{ introduced: '0' }] }] });
    const { status, output } = await fixScenario('supplement-pkg', [record]);
    assert.equal(status, 0, output);
    assert.match(output, /GHSA-ffff-0007-aaaa fixed in 1\.0\.1/);
  });

  test('compares explicit versions as semantic versions and refuses one it cannot read', async () => {
    const withList = (name, id, versions) => osv(id, name, upTo('1.0.1'), { affected: { versions } });
    // Build metadata does not distinguish versions: the candidate is listed as 1.0.1+meta.
    refusedWithoutFix(await fixScenario('listed-pkg', [withList('listed-pkg', 'GHSA-ffff-0008-aaaa', ['1.0.0', '1.0.1+meta'])]));
    // A list that names the replaced version only as 1.0.0+meta still contains it, with no fix.
    refusedWithoutFix(await fixScenario('meta-pkg', [{
      id: 'GHSA-ffff-0009-aaaa',
      affected: [{ package: { name: 'meta-pkg', ecosystem: 'npm' }, versions: ['1.0.0+meta'] }],
    }]));
    // A value that is not semver cannot be compared.
    refusedWithoutFix(await fixScenario('tag-pkg', [withList('tag-pkg', 'GHSA-ffff-0010-aaaa', ['v1.0.0'])]));
    // Listing a different version leaves the fixed range as the evidence.
    const result = await fixScenario('other-list-pkg', [withList('other-list-pkg', 'GHSA-ffff-0011-aaaa', ['0.5.0+x'])]);
    assert.equal(result.status, 0, result.output);
  });

  test('asks OSV about an npm package only from the public npm origin', async () => {
    const found = [osv('GHSA-ffff-0012-aaaa', 'origin-pkg', upTo('1.0.1'))];
    // The artifacts come from the configured public registry: credited.
    const admitted = await fixScenario('origin-pkg', found);
    assert.equal(admitted.status, 0, admitted.output);
    // The artifacts come from some other origin: ordinary window, and OSV is never asked.
    advisoryQueries.length = 0;
    const refused = await fixScenario('origin-pkg', found, CLEAN, '1.0.1', { EZCLASSIFY_DEPENDENCY_AGE_REGISTRY: 'http://127.0.0.1:9' });
    assert.equal(refused.status, 1, refused.output);
    assert.doesNotMatch(refused.output, /security fix:/);
    assert.deepEqual(advisoryQueries.filter((name) => name === 'origin-pkg'), []);
  });

  test('refuses when one of two advisories lacks fix evidence', async () => {
    refusedWithoutFix(await fixScenario('half-pkg', [
      osv('GHSA-aaaa-3333-bbbb', 'half-pkg', upTo('1.0.1')),
      osv('GHSA-aaaa-4444-bbbb', 'half-pkg', [{ introduced: '0' }]),
    ]));
  });

  test('refuses when the candidate still has an advisory of its own', async () => {
    refusedWithoutFix(await fixScenario(
      'still-pkg',
      [osv('GHSA-aaaa-5555-bbbb', 'still-pkg', upTo('1.0.1'))],
      [osv('GHSA-aaaa-6666-bbbb', 'still-pkg', [{ introduced: '1.0.1' }])],
    ));
  });

  test('ignores a withdrawn advisory, alone or beside a real one', async () => {
    const withdrawn = { withdrawn: '2026-11-01T00:00:00Z' };
    refusedWithoutFix(await fixScenario('withdrawn-pkg', [osv('GHSA-aaaa-7777-bbbb', 'withdrawn-pkg', upTo('1.0.1'), { extra: withdrawn })]));
    const { status, output } = await fixScenario('mixed-pkg', [
      osv('GHSA-aaaa-8888-bbbb', 'mixed-pkg', [{ introduced: '0' }], { extra: withdrawn }),
      osv('GHSA-aaaa-9999-bbbb', 'mixed-pkg', upTo('1.0.1')),
    ]);
    assert.equal(status, 0, output);
    assert.doesNotMatch(output, /GHSA-aaaa-8888-bbbb/);
  });

  test('fails and names the package on a malformed, partial or unreachable answer', async () => {
    for (const name of ['down-pkg', 'garbled-pkg', 'array-pkg', 'badvulns-pkg', 'badtoken-pkg', 'emptytoken-pkg', 'endless-pkg']) {
      const { status, output } = await fixScenario(name, [osv('GHSA-bbbb-1111-cccc', name, upTo('1.0.1'))]);
      assert.equal(status, 1, `${name}: ${output}`);
      assert.match(output, new RegExp(`${name}@1\\.0\\.1: the advisory source could not confirm a security fix`));
    }
  });

  test('takes the replaced version only from the same lockfile', async () => {
    mavenTimes['org.example:old:2.0'] = daysAgo(30);
    npmTimes['split-pkg'] = { '1.0.0': new Date(daysAgo(90)).toISOString(), '1.0.1': new Date(daysAgo(1)).toISOString() };
    advisories['npm:split-pkg@1.0.0'] = [osv('GHSA-bbbb-2222-cccc', 'split-pkg', upTo('1.0.1'))];
    advisories['npm:split-pkg@1.0.1'] = CLEAN;
    // The base holds the old version in another lockfile, not in the one under test.
    const dir = path.dirname(repository(lockText({}), lockText(entry('split-pkg', '1.0.1', 'sha512-bb'))));
    fs.writeFileSync(path.join(dir, 'other-lock.json'), lockText(entry('split-pkg', '1.0.0', 'sha512-aa')));
    refusedWithoutFix(await gate(path.join(dir, 'package-lock.json')));
  });

  test('credits only the fix that closes the interval containing the replaced version', async () => {
    const twoIntervals = (last) => [{ introduced: '0' }, { fixed: '0.5.0' }, { introduced: '0.9.0' }, ...last];
    const admitted = await fixScenario('twice-pkg', [osv('GHSA-bbbb-3333-cccc', 'twice-pkg', twoIntervals([{ fixed: '1.0.1' }]))]);
    assert.equal(admitted.status, 0, admitted.output);
    assert.match(admitted.output, /GHSA-bbbb-3333-cccc fixed in 1\.0\.1/);
    // The earlier interval's fix is at or below the candidate but closes another transition.
    refusedWithoutFix(await fixScenario('open-pkg', [osv('GHSA-bbbb-4444-cccc', 'open-pkg', twoIntervals([]))]));
    refusedWithoutFix(await fixScenario('later-pkg', [osv('GHSA-bbbb-5555-cccc', 'later-pkg', twoIntervals([{ fixed: '1.5.0' }]))]));
  });

  test('refuses when the candidate sits in another entry of the advisory for this package', async () => {
    const record = osv('GHSA-bbbb-6666-cccc', 'entry-pkg', upTo('1.0.1'));
    record.affected.push({
      package: { name: 'entry-pkg', ecosystem: 'npm' },
      ranges: [{ type: 'SEMVER', events: [{ introduced: '1.0.1' }, { fixed: '1.0.9' }] }],
    });
    refusedWithoutFix(await fixScenario('entry-pkg', [record]));
  });

  test('refuses an entry for this package that cannot be evaluated', async () => {
    refusedWithoutFix(await fixScenario('badver-pkg', [osv('GHSA-bbbb-7777-cccc', 'badver-pkg', [{ introduced: '0' }, { fixed: 'not-semver' }])]));
    const record = osv('GHSA-bbbb-8888-cccc', 'unevaluable-pkg', upTo('1.0.1'));
    record.affected.push({
      package: { name: 'unevaluable-pkg', ecosystem: 'npm' },
      ranges: [{ type: 'SEMVER', events: [{ introduced: '2.0.0' }, { last_affected: '2.1.0' }] }],
    });
    refusedWithoutFix(await fixScenario('unevaluable-pkg', [record]));
  });

  test('validates a detailed advisory record as strictly as a query record', async () => {
    const good = (name) => osv('GHSA-bbbb-9999-cccc', name, upTo('1.0.1'));
    const admitted = await detailScenario('ok-pkg', 'GHSA-bbbb-9999-cccc', good('idonly-ok-pkg'));
    assert.equal(admitted.status, 0, admitted.output);
    // Withdrawn in the detail: not credited, and with nothing else there is no fix.
    refusedWithoutFix(await detailScenario('gone-pkg', 'GHSA-cccc-1111-dddd', {
      ...osv('GHSA-cccc-1111-dddd', 'idonly-gone-pkg', upTo('1.0.1')), withdrawn: '2026-11-01T00:00:00Z',
    }));
    for (const [name, id, detail] of [
      ['id-pkg', 'GHSA-cccc-2222-dddd', osv('GHSA-cccc-0000-dddd', 'idonly-id-pkg', upTo('1.0.1'))],
      ['bare-pkg', 'GHSA-cccc-3333-dddd', { id: 'GHSA-cccc-3333-dddd' }],
      ['shape-pkg', 'GHSA-cccc-4444-dddd', { id: 'GHSA-cccc-4444-dddd', affected: 'all' }],
      ['wd-pkg', 'GHSA-cccc-5555-dddd', { ...osv('GHSA-cccc-5555-dddd', 'idonly-wd-pkg', upTo('1.0.1')), withdrawn: 7 }],
    ]) {
      const result = await detailScenario(name, id, detail);
      assert.equal(result.status, 1, `${name}: ${result.output}`);
      assert.match(result.output, new RegExp(`idonly-${name}@1\\.0\\.1: the advisory source could not confirm a security fix`));
    }
  });

  test('refuses a candidate that records no integrity', async () => {
    mavenTimes['org.example:old:2.0'] = daysAgo(30);
    npmTimes['noint-pkg'] = { '1.0.0': new Date(daysAgo(90)).toISOString(), '1.0.1': new Date(daysAgo(1)).toISOString() };
    advisories['npm:noint-pkg@1.0.0'] = [osv('GHSA-dddd-1111-eeee', 'noint-pkg', upTo('1.0.1'))];
    advisories['npm:noint-pkg@1.0.1'] = CLEAN;
    const head = { 'node_modules/noint-pkg': { version: '1.0.1', resolved: `${base}/noint-pkg/-/noint-pkg-1.0.1.tgz` } };
    refusedWithoutFix(await gate(repository(lockText(entry('noint-pkg', '1.0.0')), lockText(head))));
  });

  test('refuses a young package that is new on the head', async () => {
    mavenTimes['org.example:old:2.0'] = daysAgo(30);
    npmTimes['new-pkg'] = { '1.0.1': new Date(daysAgo(1)).toISOString() };
    refusedWithoutFix(await gate(repository(lockText({}), lockText(entry('new-pkg', '1.0.1', 'sha512-bb')))));
  });

  test('refuses when the base lockfile cannot be read, and says so', async () => {
    advisories['npm:unreadable-pkg@1.0.0'] = [osv('GHSA-dddd-2222-eeee', 'unreadable-pkg', upTo('1.0.1'))];
    for (const [baseLock, env] of [[null, {}], ['{ not json', {}], [lockText(entry('unreadable-pkg', '1.0.0')), { EZCLASSIFY_DEPENDENCY_AGE_BASE_REF: 'no-such-ref' }]]) {
      mavenTimes['org.example:old:2.0'] = daysAgo(30);
      npmTimes['unreadable-pkg'] = { '1.0.0': new Date(daysAgo(90)).toISOString(), '1.0.1': new Date(daysAgo(1)).toISOString() };
      const result = await gate(repository(baseLock, lockText(entry('unreadable-pkg', '1.0.1', 'sha512-bb'))), env);
      refusedWithoutFix(result);
      assert.match(result.output, /base lockfile could not be read/);
    }
  });

  test('admits a young version the base lockfile already holds unchanged, asking no advisory source', async () => {
    npmTimes['held-pkg'] = { '1.0.1': new Date(daysAgo(1)).toISOString() };
    mavenTimes['org.example:old:2.0'] = daysAgo(30);
    const text = lockText(entry('held-pkg', '1.0.1'));
    const { status, output } = await gate(repository(text, text), { EZCLASSIFY_DEPENDENCY_AGE_ADVISORY_API: 'http://127.0.0.1:1' });
    assert.equal(status, 0, output);
    assert.match(output, /0 security fix\(es\) and 1 already locked unchanged on the base/);
  });

  test('refuses a young version whose integrity differs from the one the base holds', async () => {
    npmTimes['swapped-pkg'] = { '1.0.1': new Date(daysAgo(1)).toISOString() };
    mavenTimes['org.example:old:2.0'] = daysAgo(30);
    refusedWithoutFix(await gate(repository(
      lockText(entry('swapped-pkg', '1.0.1', 'sha512-aaa')),
      lockText(entry('swapped-pkg', '1.0.1', 'sha512-bbb')),
    )));
  });

  test('judges two npm artifacts of one name and version on their own identities', async () => {
    npmTimes['twin-pkg'] = { '1.0.1': new Date(daysAgo(1)).toISOString() };
    mavenTimes['org.example:old:2.0'] = daysAgo(30);
    const copy = (integrity) => ({ version: '1.0.1', resolved: `${base}/twin-pkg/-/twin-pkg-1.0.1.tgz`, integrity });
    const lock = (...copies) =>
      lockText({
        'node_modules/twin-pkg': copy(copies[0]),
        ...(copies[1] === undefined ? {} : { 'node_modules/host/node_modules/twin-pkg': copy(copies[1]) }),
      });
    const result = await gate(repository(lock('sha512-same'), lock('sha512-other', 'sha512-same')));
    assert.equal(result.status, 1, result.output);
    assert.equal(result.output.match(/twin-pkg@1\.0\.1 published/g)?.length, 1, result.output);
  });

  test('refuses a replacement served from another registry origin than the base', async () => {
    const admitted = await fixScenario('origin-pkg', [osv('GHSA-dddd-3333-eeee', 'origin-pkg', upTo('1.0.1'))]);
    assert.equal(admitted.status, 0, admitted.output);
    npmTimes['moved-pkg'] = { '1.0.0': new Date(daysAgo(90)).toISOString(), '1.0.1': new Date(daysAgo(1)).toISOString() };
    advisories['npm:moved-pkg@1.0.0'] = [osv('GHSA-dddd-4444-eeee', 'moved-pkg', upTo('1.0.1'))];
    advisories['npm:moved-pkg@1.0.1'] = CLEAN;
    refusedWithoutFix(await gate(repository(
      lockText(entry('moved-pkg', '1.0.0')),
      lockText(entry('moved-pkg', '1.0.1', 'sha512-bb', base.replace('127.0.0.1', 'localhost'))),
    )));
  });

  test('never admits a young Maven artifact, which has no base', async () => {
    mavenTimes['org.example:fresh-maven:1.0'] = daysAgo(1);
    const { status, output } = await run(['org.example:fresh-maven:1.0'], {
      env: { EZCLASSIFY_DEPENDENCY_AGE_BASE_REF: 'HEAD' },
    });
    assert.equal(status, 1);
    assert.match(output, /org\.example:fresh-maven:1\.0 published/);
  });

  describe('base from the CI event', () => {
    const git = (dir, ...args) =>
      execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.test', '-C', dir, ...args], {
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'ignore'],
      }).trim();

    // A shallow clone, as actions/checkout leaves one, whose origin has since gained a base
    // commit the clone does not hold. The clone's own commit locks `headText`. The origin's
    // branch then advances once more, so only the exact event sha is the right base.
    function shallowClone(baseText, headText) {
      const origin = fs.mkdtempSync(path.join(os.tmpdir(), 'java-age-origin-'));
      git(origin, 'init', '-q', '-b', 'main');
      git(origin, 'commit', '-q', '--allow-empty', '-m', 'initial');
      const clone = fs.mkdtempSync(path.join(os.tmpdir(), 'java-age-clone-'));
      execFileSync('git', ['clone', '-q', '--depth=1', `file://${origin}`, clone]);
      fs.writeFileSync(path.join(origin, 'package-lock.json'), baseText);
      git(origin, 'add', '-A');
      git(origin, 'commit', '-q', '-m', 'base');
      const baseSha = git(origin, 'rev-parse', 'HEAD');
      fs.writeFileSync(path.join(origin, 'package-lock.json'), lockText({}));
      git(origin, 'commit', '-q', '-am', 'branch moved on');
      fs.writeFileSync(path.join(clone, 'package-lock.json'), headText);
      git(clone, 'add', '-A');
      git(clone, 'commit', '-q', '-m', 'head');
      return { file: path.join(clone, 'package-lock.json'), baseSha };
    }

    const eventFile = (event) => {
      const file = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'java-age-event-')), 'event.json');
      fs.writeFileSync(file, JSON.stringify(event));
      return file;
    };

    function clone(name) {
      mavenTimes['org.example:old:2.0'] = daysAgo(30);
      npmTimes[name] = { '1.0.0': new Date(daysAgo(90)).toISOString(), '1.0.1': new Date(daysAgo(1)).toISOString() };
      advisories[`npm:${name}@1.0.0`] = [osv('GHSA-eeee-ci00-ffff', name, upTo('1.0.1'))];
      advisories[`npm:${name}@1.0.1`] = CLEAN;
      records['GHSA-eeee-ci00-ffff'] = advisories[`npm:${name}@1.0.0`][0];
      return shallowClone(lockText(entry(name, '1.0.0', 'sha512-aa')), lockText(entry(name, '1.0.1', 'sha512-bb')));
    }
    const ci = (file, event) => run(['org.example:old:2.0'], { npm: file, env: { GITHUB_EVENT_PATH: eventFile(event) } });

    test('compares the pull request event base sha even after the base branch advanced', async () => {
      const { file, baseSha } = clone('pr-pkg');
      const { status, output } = await ci(file, { pull_request: { base: { sha: baseSha } } });
      assert.equal(status, 0, output);
      assert.match(output, /security fix: pr-pkg@1\.0\.1/);
    });

    test('compares the push event before sha even after the branch advanced', async () => {
      const { file, baseSha } = clone('push-pkg');
      const { status, output } = await ci(file, { before: baseSha });
      assert.equal(status, 0, output);
      assert.match(output, /security fix: push-pkg@1\.0\.1/);
    });

    test('admits nothing when a given base ref has no merge base with HEAD', async () => {
      const { file, baseSha } = clone('nomerge-pkg');
      const dir = path.dirname(file);
      git(dir, 'fetch', '-q', '--no-tags', '--depth=1', 'origin', baseSha);
      git(dir, 'branch', 'unrelated-base', baseSha);
      const { status, output } = await run(['org.example:old:2.0'], {
        npm: file,
        env: { EZCLASSIFY_DEPENDENCY_AGE_BASE_REF: 'unrelated-base' },
      });
      assert.equal(status, 1, output);
      assert.match(output, /base lockfile could not be read/);
      assert.doesNotMatch(output, /security fix:/);
    });

    test('ignores the moving GITHUB_BASE_REF branch tip', async () => {
      const { file } = clone('tip-pkg');
      const { status, output } = await run(['org.example:old:2.0'], { npm: file, env: { GITHUB_BASE_REF: 'main' } });
      assert.equal(status, 1, output);
      assert.doesNotMatch(output, /security fix:/);
    });

    test('ignores an all-zero or malformed before and says the base could not be read', async () => {
      const { file } = clone('zero-pkg');
      for (const before of ['0'.repeat(40), 'not-a-sha', 7]) {
        const { status, output } = await ci(file, { before });
        assert.equal(status, 1, output);
        assert.match(output, /zero-pkg@1\.0\.1 published/);
        assert.match(output, /base lockfile could not be read/);
      }
    });

    test('refuses when the event commit cannot be fetched', async () => {
      const { file } = clone('nofetch-pkg');
      const { status, output } = await ci(file, { before: 'a'.repeat(40) });
      assert.equal(status, 1, output);
      assert.match(output, /nofetch-pkg@1\.0\.1 published/);
      assert.match(output, /base lockfile could not be read/);
      assert.doesNotMatch(output, /security fix:/);
    });
  });
});

describe('semver ordering', () => {
  const order = (a, b) => compareSemver(parseSemver(a), parseSemver(b));

  test('accepts valid versions and rejects the rest', () => {
    for (const valid of ['0.0.0', '1.0.157', '1.0.0-alpha.1', '1.0.0-0.3.7', '1.0.0+build.5']) {
      assert.notEqual(parseSemver(valid), null, valid);
    }
    for (const invalid of ['1', '1.0', '01.0.0', '1.0.0-', '1.0.0-01', 'v1.0.0', '1.0.0.0', '', ' 1.0.0']) {
      assert.equal(parseSemver(invalid), null, invalid);
    }
    assert.equal(parseSemver(undefined), null);
  });

  test('orders the core numerically and the prerelease chain by the specification', () => {
    assert.equal(order('1.0.9', '1.0.10'), -1);
    assert.equal(order('1.10.0', '1.9.9'), 1);
    const chain = ['1.0.0-alpha', '1.0.0-alpha.1', '1.0.0-alpha.beta', '1.0.0-beta', '1.0.0-beta.2', '1.0.0-beta.11', '1.0.0-rc.1', '1.0.0'];
    for (let index = 1; index < chain.length; index += 1) {
      assert.equal(order(chain[index - 1], chain[index]), -1, `${chain[index - 1]} < ${chain[index]}`);
    }
    assert.equal(order('1.0.0+a', '1.0.0+b'), 0);
  });
});
