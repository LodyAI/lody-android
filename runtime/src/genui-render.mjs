// Bundles Lody's `@lody/genui` runtime with the Android QuickJS bridge (`src/genui-entry.ts`)
// into one classic ES2020 IIFE script (`markdown/GenuiRender.js`). The runtime source comes
// from the enclosing Lody checkout (`packages/genui`), or from `LODY_GENUI_ROOT` / `../genui`;
// acorn and acorn-jsx always resolve from this package's pinned dependencies.
import { build } from 'esbuild';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const androidRoot = path.resolve(root, '..');

export function genuiSourceRoot() {
  const candidates = [
    process.env.LODY_GENUI_ROOT,
    // Lody checkout: apps/mobile/android -> packages/genui.
    path.resolve(androidRoot, '../../../packages/genui'),
    // Standalone checkout: copied one level up next to `shared/`.
    path.resolve(androidRoot, '../genui'),
  ].filter(Boolean);
  const found = candidates.find((candidate) => existsSync(path.join(candidate, 'src/index.ts')));
  if (!found) {
    throw new Error(`@lody/genui not found (tried ${candidates.join(', ')})`);
  }
  return found;
}

// acorn-jsx `require`s acorn while @lody/genui imports it: resolve both as ESM so the
// bundle carries a single acorn instance.
const pinned = {
  name: 'genui-pinned-dependencies',
  setup(context) {
    context.onResolve({ filter: /^acorn(-jsx)?$/ }, async (args) => {
      if (args.pluginData === 'pinned') return undefined;
      const resolved = await context.resolve(args.path, {
        kind: 'import-statement',
        resolveDir: root,
        pluginData: 'pinned',
      });
      return resolved.errors.length > 0 ? { errors: resolved.errors } : { path: resolved.path };
    });
  },
};

export async function buildGenuiRender() {
  const genui = genuiSourceRoot();
  const result = await build({
    entryPoints: [path.join(root, 'src/genui-entry.ts')],
    alias: { '@lody/genui': path.join(genui, 'src/index.ts') },
    plugins: [pinned],
    bundle: true,
    format: 'iife',
    platform: 'neutral',
    // QuickJS implements ES2023; keep output conservative and dependency-free.
    target: 'es2020',
    minify: true,
    legalComments: 'none',
    write: false,
  });
  return result.outputFiles[0].text;
}
