import { z } from 'zod'

export const controlNodeStateSchema = z.enum([
  'STOPPED',
  'STARTING',
  'RUNNING',
  'STOPPING',
  'CRASHED',
])

export const controlNodeInfoSchema = z.object({
  nodeId: z.number().int().positive(),
  port: z.number().int().positive(),
  state: controlNodeStateSchema,
})

/** Matches the gateway's GET /control/status reply. */
export const controlStatusSchema = z.object({
  enabled: z.boolean(),
  busy: z.boolean(),
  activeOperation: z.string().nullable(),
  nodes: z.array(controlNodeInfoSchema),
  message: z.string().optional(),
})

export const controlActionTypeSchema = z.enum([
  'stopped',
  'restarted',
  'started',
  'leader_failed',
])

/** Matches the gateway's successful POST control action reply. */
export const controlActionResultSchema = z.object({
  ok: z.literal(true),
  action: controlActionTypeSchema,
  nodeId: z.number().int().positive(),
  state: controlNodeStateSchema,
  message: z.string(),
  leaderId: z.number().int().positive().optional(),
  term: z.number().int().nonnegative().optional(),
})

export const controlErrorSchema = z.object({
  error: z.string(),
})
