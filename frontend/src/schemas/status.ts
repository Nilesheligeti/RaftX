import { z } from 'zod'

export const roleSchema = z.enum(['LEADER', 'FOLLOWER', 'CANDIDATE'])

export const peerInfoSchema = z.object({
  id: z.number().int(),
  address: z.string(),
  matchIndex: z.number().int(),
  nextIndex: z.number().int(),
})

export const raftEventTypeSchema = z.enum([
  'NODE_STARTED',
  'ELECTION_TIMEOUT',
  'ELECTION_STARTED',
  'VOTE_REQUEST_SENT',
  'VOTE_REQUEST_RESPONSE',
  'VOTE_COUNT_UPDATED',
  'ELECTION_FAILED',
  'LEADER_ELECTED',
  'LEADER_STEPPED_DOWN',
  'APPEND_ENTRIES_SENT',
  'APPEND_ENTRIES_RECEIVED',
  'APPEND_ENTRIES_RESPONSE',
  'LOG_REPLICATION_PROGRESS',
  'FOLLOWER_LOG_SYNCED',
  'COMMIT_INDEX_ADVANCED',
  'SNAPSHOT_SENT',
  'SNAPSHOT_INSTALLED',
])

export const raftEventDetailValueSchema = z.union([
  z.string(),
  z.number(),
  z.boolean(),
  z.null(),
])

export const raftEventSchema = z.object({
  seq: z.number().int().positive(),
  timestampMs: z.number().int().nonnegative(),
  nodeId: z.number().int(),
  type: raftEventTypeSchema,
  term: z.number().int().nonnegative(),
  details: z.record(z.string(), raftEventDetailValueSchema),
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
  bootId: z.string(),
  events: z.array(raftEventSchema),
})

export type NodeStatusPayload = z.infer<typeof nodeStatusSchema>
