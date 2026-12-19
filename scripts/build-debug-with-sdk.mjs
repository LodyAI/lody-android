import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, createReadStream, existsSync, mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const lock = JSON.parse(readFileSync(join(root, 'rust-uniffi.lock.json'), 'utf8'));
const abis = ['arm64-v8a', 'armeabi-v7a', 'x86_64'];
const libraries = abis.map(abi => `jniLibs/${abi}/liblody_mobile_uniffi.so`);
const bindings = 'uniffi/lody_mobile_uniffi/lody_mobile_uniffi.kt';
if (process.argv.length > 3) throw new Error('Usage: node scripts/build-debug-with-sdk.mjs [archive]');
if (existsSync(join(root, 'app/build/generated/uniffi/kotlin', bindings)) ||
    libraries.some(name => existsSync(join(root, 'app/src/main', name)))) {
  throw new Error('Local Rust outputs found. Use a clean checkout for the pinned SDK.');
}

const work = mkdtempSync(join(tmpdir(), 'lody-debug-sdk-'));
try {
  const file = `lody-mobile-uniffi-android-${lock.tag}.tar.gz`;
  const archive = join(work, file);
  if (process.argv[2]) {
    copyFileSync(resolve(process.argv[2]), archive);
  } else {
    execFileSync('gh', ['release', 'download', lock.tag, '-R', 'LodyAI/Lody', '-p', file, '-D', work]);
  }
  if (statSync(archive).size !== lock.androidArchiveBytes) throw new Error('Android SDK size mismatch');
  const hash = createHash('sha256');
  for await (const chunk of createReadStream(archive)) hash.update(chunk);
  if (hash.digest('hex') !== lock.androidArchiveSha256) throw new Error('Android SDK SHA-256 mismatch');
  execFileSync('tar', ['-xzf', archive, '-C', work, ...libraries, bindings]);
  for (const entry of [...libraries, bindings]) {
    const stat = statSync(join(work, entry));
    if (!stat.isFile() || !stat.size) throw new Error(`Missing SDK component ${entry}`);
  }
  execFileSync('./gradlew', [`-Plody.debugRustSdk=${work}`, ':app:assembleDebug'], {
    cwd: root, stdio: 'inherit',
  });
} finally {
  rmSync(work, { recursive: true, force: true });
}
