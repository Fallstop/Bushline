import { parseArgs } from 'node:util';
import { resolve } from 'node:path';
import { prepare } from './prepare';
import { localRuntime, publishLocal } from './publish-local';

const { values } = parseArgs({ options: {
  input: { type: 'string' }, stage: { type: 'string' },
  local: { type: 'boolean', default: false }, 'dry-run': { type: 'boolean', default: false },
  'persist-to': { type: 'string', default: '.wrangler/state' },
} });
if (!values.input || (values.local && (!values.stage || values['dry-run']))) {
  throw Error('Use --input INPUT [--dry-run | --stage NEW_DIRECTORY [--local --persist-to DIRECTORY]]');
}
const stage = values['dry-run'] ? undefined : values.stage && resolve(values.stage);
const plan = await prepare(resolve(values.input), stage);
if (values.local) {
  const runtime = localRuntime(values['persist-to']);
  try { await publishLocal(plan, runtime); } finally { await runtime.dispose(); }
}
console.log(JSON.stringify({
  mode: values.local ? 'local-r2' : stage ? 'staged' : 'dry-run',
  packs: plan.catalogue.packs, objects: plan.catalogue.objects.length,
  artifactBytes: plan.catalogue.objects.reduce((sum, o) => sum + o.bytes, 0),
  cataloguePublishedLast: values.local,
}, null, 2));
