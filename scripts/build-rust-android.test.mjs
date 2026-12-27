import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';

const REPO_ROOT = path.resolve(import.meta.dirname, '..');
const SCRIPT = path.join(import.meta.dirname, 'build-rust-android.sh');
const BRIDGE_KT = path.join(
  REPO_ROOT,
  'app/src/main/kotlin/app/lody/android/runtime/rust/MobileClientBridge.kt',
);

const VALID_UNIFFI_KT = `package uniffi.lody_mobile_uniffi

open class MobileLodyClient: Disposable, AutoCloseable {
    fun \`start\`() {}
    fun \`suspend\`() {}
    fun \`resume\`() {}
    fun \`trimMemory\`() {}
    fun \`stop\`() {}
    fun \`executeJson\`() {}
    fun \`verifyPlaintextWorkspace\`() {}
    fun \`setTodayEventListener\`() {}
    fun \`todayListDates\`() {}
    fun \`todayOpenPage\`() {}
    fun \`todayClosePage\`() {}
    fun \`todayCloseAll\`() {}
    fun \`todayGetSubtree\`() {}
    fun \`todayResolveImage\`() {}
    fun \`todayCommand\`() {}
    fun \`todayExtract\`() {}
    fun \`todayAppendSession\`() {}
}

data class MobileProductionConfig (
    var serverId: String,
    var baseDataDir: String,
)

sealed class MobileE2eeState {
    companion object
}

sealed class MobileClientEventKind {
    companion object
}

sealed class MobileClientException: kotlin.Exception() {
    class Failed(
        val code: String,
        val detail: String,
    ) : MobileClientException()
}

public interface MobileAuthBridge {
    companion object
}

public interface MobileKekCustodyBridge {
    companion object
}

public interface MobilePasskeyBridge {
    companion object
}

public interface MobileEventListener {
    companion object
}

public interface MobileTodayEventListener {
    companion object
}

sealed class MobileTodayCommand {
    companion object
}

sealed class MobileTodayEvent {
    companion object
}

enum class MobileTodayNodeKind {
    TEXT,
}

data class MobileTodayImage (
    var assetId: String,
)

fun \`openMobileLodyClientProduction\`(config: MobileProductionConfig): MobileLodyClient {
    error("stub")
}

fun \`todayImageDisplayBoxFor\`() {}
fun \`todayNodeLink\`() {}
`;

function runScript(args) {
  return spawnSync('bash', [SCRIPT, ...args], {
    encoding: 'utf8',
  });
}

test('verify_generated_bindings accepts HEAD UniFFI 0.32.2 Kotlin output contract', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'lody-uniffi-verify-'));
  try {
    const ktFile = path.join(dir, 'lody_mobile_uniffi.kt');
    await writeFile(ktFile, VALID_UNIFFI_KT);

    const result = runScript(['--verify-bindings', ktFile]);
    assert.equal(result.status, 0, result.stderr);
    assert.match(result.stdout, /Verified all 34 UniFFI 0\.32\.2 Kotlin symbols/);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('verify_generated_bindings rejects missing MobileProductionConfig even with removed MobileClientConfig', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'lody-uniffi-verify-'));
  try {
    const ktFile = path.join(dir, 'lody_mobile_uniffi.kt');
    const stale = VALID_UNIFFI_KT.replace(
      'data class MobileProductionConfig (',
      'data class MobileClientConfig (',
    );
    assert.notEqual(stale, VALID_UNIFFI_KT);
    await writeFile(ktFile, stale);

    const result = runScript(['--verify-bindings', ktFile]);
    assert.notEqual(result.status, 0);
    assert.match(
      result.stderr,
      /ERROR: Missing expected UniFFI Kotlin symbol: class MobileProductionConfig/,
    );
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('verify_generated_bindings rejects missing openMobileLodyClientProduction even with removed createMobileLodyClient', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'lody-uniffi-verify-'));
  try {
    const ktFile = path.join(dir, 'lody_mobile_uniffi.kt');
    const stale = VALID_UNIFFI_KT.replace(
      'fun `openMobileLodyClientProduction`(',
      'fun `createMobileLodyClient`(',
    );
    assert.notEqual(stale, VALID_UNIFFI_KT);
    await writeFile(ktFile, stale);

    const result = runScript(['--verify-bindings', ktFile]);
    assert.notEqual(result.status, 0);
    assert.match(
      result.stderr,
      /ERROR: Missing expected UniFFI Kotlin symbol: fun `openMobileLodyClientProduction`/,
    );
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('verify_generated_bindings handles missing, empty, and missing-argument invocations', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'lody-uniffi-verify-'));
  try {
    const missingFile = path.join(dir, 'does-not-exist.kt');
    let result = runScript(['--verify-bindings', missingFile]);
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /ERROR: Expected UniFFI Kotlin file missing:/);

    const emptyFile = path.join(dir, 'empty.kt');
    await writeFile(emptyFile, '');
    result = runScript(['--verify-bindings', emptyFile]);
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /ERROR: Expected UniFFI Kotlin file missing:/);

    result = runScript(['--verify-bindings']);
    assert.equal(result.status, 2);
    assert.match(result.stderr, /--verify-bindings requires a file path/);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('build script aligns with MobileClientBridge.kt and supports --dry-run', async () => {
  const [scriptText, bridgeText] = await Promise.all([
    readFile(SCRIPT, 'utf8'),
    readFile(BRIDGE_KT, 'utf8'),
  ]);
  assert.doesNotMatch(scriptText, /MobileClientConfig/);
  assert.match(bridgeText, /\$UNIFFI_PKG\.MobileProductionConfig/);
  assert.match(bridgeText, /openMobileLodyClientProduction/);

  const mockRepo = await mkdtemp(path.join(tmpdir(), 'lody-mock-repo-'));
  try {
    await mkdir(path.join(mockRepo, 'apps/cli-rs/crates/lody-mobile-uniffi'), {
      recursive: true,
    });
    const result = runScript(['--lody-repo', mockRepo, '--dry-run']);
    assert.equal(result.status, 0, result.stderr);
    assert.match(result.stdout, /Dry run complete\./);
  } finally {
    await rm(mockRepo, { recursive: true, force: true });
  }
});
