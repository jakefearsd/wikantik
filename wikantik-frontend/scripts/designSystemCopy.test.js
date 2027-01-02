import { spawnSync } from 'node:child_process';
import { expect, it } from 'vitest';

// `npm run lint` runs this check too; bin/run-tests.sh calls eslint itself, so there this test is what guards the copy.
it('nobody edited the copy of the design system', () => {
  const { status, stdout, stderr } = spawnSync(process.execPath, ['src/design-system/check-copy.mjs'], { encoding: 'utf8' });
  expect(status, stdout + stderr).toBe(0);
});
