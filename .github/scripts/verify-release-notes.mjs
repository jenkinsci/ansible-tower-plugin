// Run with Node 24 and a checkout of the exact Release Drafter SHA used by CD.
// Use its real parser and categorizer rather than reimplementing their semantics.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';

const upstream = path.resolve(process.argv[2] ?? '.release-drafter');
const load = (file) => import(pathToFileURL(path.join(upstream, file)));
const { parse } = await load('node_modules/yaml/dist/index.js');
const { parseCategories } = await load('src/actions/drafter/config/parse-categories.ts');
const { configSchemaDefaults } = await load('src/actions/drafter/config/schemas/config.schema.ts');
const { categorizePullRequests } = await load('src/actions/drafter/lib/build-release-payload/categorize-pull-requests.ts');
const config = parse(fs.readFileSync('.github/release-drafter.yml', 'utf8'));
const categories = parseCategories({ categories: config.categories }, configSchemaDefaults);

function category(labels, files) {
  const pr = {
    title: 'Fixture change',
    labels: { nodes: labels.map((name) => ({ name })) },
    changedFiles: files,
  };
  const [uncategorized, groups] = categorizePullRequests({
    pullRequests: [pr], config: { categories },
  });
  assert.equal(uncategorized.length, 0);
  return groups.filter((group) => group.pullRequests.length).map((group) => group.title);
}

assert.deepEqual(category([], ['src/main/java/Example.java']), ['🚀 Runtime changes']);
assert.deepEqual(category(['bug'], ['src/main/java/Example.java', 'README.md']), ['🐛 Bug fixes']);
assert.deepEqual(category(['enhancement'], ['src/main/java/Example.java']), ['🚀 New features and improvements']);
assert.deepEqual(category(['breaking', 'bug'], ['src/main/java/Example.java']), ['💥 Breaking changes']);
assert.deepEqual(category(['maintenance'], ['src/main/java/Example.java']), ['👻 Maintenance']);
assert.deepEqual(category([], ['docs/UPGRADING.md']), ['✍ Other changes']);
assert.deepEqual(category(['documentation'], ['README.md']), ['📝 Documentation updates']);
for (const label of ['skip-changelog', 'no-changelog', 'reverted', 'invalid']) {
  assert.deepEqual(category([label], ['src/main/java/Example.java']), []);
}

// Same user-facing-category filter used by interesting-category-action v1.2.1.
const interesting = /[💥🚨🎉🐛⚠🚀🌐👷]|:(boom|tada|construction_worker):/u;
assert(interesting.test(category([], ['src/main/java/Example.java']).join('\n')));
assert(!interesting.test(category([], ['docs/UPGRADING.md']).join('\n')));
assert(!interesting.test(category(['documentation'], ['README.md']).join('\n')));
console.log('Release notes: 11 classification/exclusion cases and CD eligibility checks passed');
