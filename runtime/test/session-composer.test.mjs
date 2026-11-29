import assert from 'node:assert/strict';
import test from 'node:test';
import { resolveSessionComposerState } from '../vendor/cloud-runtime/src/protocol/session-composer.ts';
import { permissionModeFor } from '../vendor/cloud-runtime/src/protocol/capability.ts';

test('composer resolves runtime baseline, queued turns, sticky Role and generic model options', () => {
  const fromRuntime = resolveSessionComposerState({
    history: [
      {
        id: 'u1',
        role: 'user',
        inputConfig: {
          modelId: 'sonnet',
          modeId: 'plan',
          agentRoleId: 'reviewer',
          configOptionValues: { effort: 'low', plan_mode: true },
        },
      },
    ],
    acpRuntimeConfig: {
      acpSessionId: 'acp-1',
      basedOnUserTurnId: 'u1',
      revision: 2,
      modeId: 'auto',
      modelId: 'opus',
      configOptionValues: { effort: 'high', plan_mode: false },
    },
  });
  assert.equal(fromRuntime.composerTurnKey, 'turn:u1');
  assert.deepEqual(fromRuntime.composer, {
    modelId: 'opus',
    modeId: 'auto',
    effort: 'high',
    configOptionValues: { plan_mode: false },
    agentRoleId: 'reviewer',
    mcpServerIds: [],
  });

  // Queued turn blocks older runtime snapshot and keeps stable turnKey on promotion.
  const queued = resolveSessionComposerState({
    history: [
      {
        id: 'u1',
        role: 'user',
        inputConfig: { modelId: 'sonnet', agentRoleId: 'reviewer' },
      },
    ],
    messageQueue: [
      {
        $cid: 'q1',
        userTurnId: 'u2',
        acpSessionConfig: {
          modelId: 'haiku',
          modeId: 'acceptEdits',
          configOptionValues: { effort: 'medium' },
        },
      },
    ],
    acpRuntimeConfig: {
      acpSessionId: 'acp-1',
      basedOnUserTurnId: 'u1',
      revision: 3,
      modelId: 'opus',
      modeId: 'plan',
    },
  });
  assert.equal(queued.composerTurnKey, 'turn:u2');
  assert.deepEqual(queued.composer, {
    modelId: 'haiku',
    modeId: 'acceptEdits',
    effort: 'medium',
    agentRoleId: 'reviewer',
    mcpServerIds: [],
  });
});

test('permissionModeFor resolves builtin defaults and modeId on generic mode selectors', () => {
  assert.equal(
    permissionModeFor(
      {
        cliType: 'builtin',
        agentType: 'claude',
        modes: [
          { id: 'default', name: 'Manual' },
          { id: 'auto', name: 'Auto' },
        ],
      },
      {},
    )?.value,
    'auto',
  );
  assert.equal(
    permissionModeFor(
      {
        cliType: 'builtin',
        agentType: 'deepseek',
        modes: [
          { id: 'read-only', name: 'Read only' },
          { id: 'workspace-write', name: 'Workspace write' },
        ],
        legacyModes: [],
        configOptions: [
          {
            id: 'mode',
            name: 'Permission',
            category: 'mode',
            type: 'select',
            currentValue: 'read-only',
            options: [
              { id: 'read-only', name: 'Read only' },
              { id: 'workspace-write', name: 'Workspace write' },
            ],
          },
        ],
      },
      { modeId: 'workspace-write' },
    )?.value,
    'workspace-write',
  );
});
