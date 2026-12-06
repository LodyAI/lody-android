import { z } from 'zod/v4';

export const SessionPreviewParams = z.object({
  sessionId: z.string().min(1),
  userId: z.string(),
  action: z.enum(['create', 'status', 'revoke']).optional(),
  restart: z.boolean().optional(),
  stopProcess: z.boolean().optional(),
}).meta({ id: 'SessionPreviewParams' });

export const SessionPreviewResult = z.object({
  url: z.string().min(1).optional(),
  expiresAt: z.number().optional(),
  active: z.boolean().optional(),
  error: z.string().optional(),
  message: z.string().optional(),
  status: z.number().int().optional(),
}).meta({ id: 'SessionPreviewResult' });

const operationId = z.string().min(1);
const avd = z.string().regex(/^[a-zA-Z0-9_.-]{1,200}$/);
const baseControl = { workspaceId: z.string().min(1), sessionId: z.string().min(1), userId: z.string() };
const listCmd = z.object({ action: z.literal('list') });
const statusCmd = z.object({ action: z.literal('status'), operationId: operationId.optional() });
const stopCmd = z.object({ action: z.literal('stop'), operationId, shutdownDevice: z.boolean().optional() });
const rect = { x: z.number(), y: z.number(), width: z.number(), height: z.number() };

const deviceControlResult = <TId extends z.ZodRawShape, TExtra extends z.ZodRawShape = {}>(idShape: TId, extra?: TExtra) =>
  z.object({
    type: z.string().optional(),
    sessionId: z.string().optional(),
    success: z.boolean().optional(),
    devices: z.array(z.object({
      ...idShape,
      name: z.string(),
      runtime: z.string(),
      deviceType: z.string(),
      state: z.string(),
      available: z.boolean(),
      unavailableReason: z.string().optional(),
      occupancy: z.enum(['available', 'this-session', 'other-session']),
    })).optional(),
    ...extra,
    preview: z.object({
      operationId,
      ...idShape,
      phase: z.enum(['preparing', 'booting', 'connecting', 'ready', 'closed', 'failed']),
      transport: z.enum(['local', 'remote']),
      viewerUrl: z.string().min(1).optional(),
      message: z.string().optional(),
    }).optional(),
    error: z.string().optional(),
    status: z.number().int().optional(),
    message: z.string().optional(),
    capabilities: z.record(z.string(), z.number().int()).optional(),
  });

export const IosSimulatorControlParams = z.object({
  ...baseControl,
  command: z.discriminatedUnion('action', [
    listCmd,
    z.object({ action: z.literal('exterior'), udid: z.string().min(1) }),
    z.object({ action: z.literal('start'), udid: z.string().min(1) }),
    statusCmd,
    stopCmd,
  ]),
}).meta({ id: 'IosSimulatorControlParams' });

export const IosSimulatorControlResult = deviceControlResult({ udid: z.string().min(1) }, {
  exterior: z.object({
    geometry: z.object({
      width: z.number(),
      height: z.number(),
      screen: z.object({ ...rect, radius: z.number() }),
      buttons: z.array(z.object({ ...rect, button: z.enum(['home', 'lock', 'volume-up', 'volume-down', 'action']) })),
    }),
    pngBase64: z.string(),
  }).optional(),
}).meta({ id: 'IosSimulatorControlResult' });

/** Android preview: exact AVD names (`id`), no bezel artwork, optional quality preset. */
export const AndroidEmulatorControlParams = z.object({
  ...baseControl,
  command: z.discriminatedUnion('action', [
    listCmd,
    z.object({ action: z.literal('start'), id: avd, quality: z.enum(['saver', 'balanced', 'clear']).optional() }),
    statusCmd,
    stopCmd,
  ]),
}).meta({ id: 'AndroidEmulatorControlParams' });

export const AndroidEmulatorControlResult = deviceControlResult({ id: z.string().min(1) }).meta({
  id: 'AndroidEmulatorControlResult',
});
