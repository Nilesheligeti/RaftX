import { z } from 'zod'

export const roleSchema = z.enum(['LEADER', 'FOLLOWER', 'CANDIDATE'])

export const peerInfoSchema = z.object({
  id: z.number().int(),
  address: z.string(),
  matchIndex: z.number().int(),
  nextIndex: z.number().int(),
})

/** Matches StatusController.StatusResponse. */
export const nodeStatusSchema = z.object({
  nodeId: z.number().int(),
  host: z.string(),
  port: z.number().int(),
  dataDir: z.string(),
  role: roleSchema,
  currentTerm: z.number().int().nonnegative(),
  votedFor: z.number().int(),
  leaderId: z.number().int(),
  lastLogIndex: z.number().int().nonnegative(),
  commitIndex: z.number().int().nonnegative(),
  snapshotIndex: z.number().int().nonnegative(),
  lastHeartbeatTime: z.number().int().nonnegative(),
  uptimeMs: z.number().nonnegative(),
  peers: z.array(peerInfoSchema),
})

export type NodeStatusPayload = z.infer<typeof nodeStatusSchema>
