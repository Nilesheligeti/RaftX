import axios from 'axios'
import { STATUS_TIMEOUT_MS } from '@/config/env'
import { nodeStatusSchema } from '@/schemas/status'
import type { NodeStatus } from '@/types/api'
import {
  describeTransportError,
  NodeStatusError,
  statusClient,
} from './http'

/**
 * GET /status on one node.
 * - Network error/timeout: NodeStatusError with a short message.
 * - Non-200: NodeStatusError("Node replied HTTP xxx").
 * - Valid JSON that does not match the contract: invalid-response error.
 */
export async function fetchNodeStatus(baseUrl: string): Promise<NodeStatus> {
  try {
    const response = await statusClient.get<unknown>('/status', {
      baseURL: baseUrl,
      headers: { 'Cache-Control': 'no-cache' },
    })
    const parsed = nodeStatusSchema.safeParse(response.data)
    if (!parsed.success) {
      throw new NodeStatusError(
        'invalid-response',
        'Unexpected response from node: the status payload does not match the API contract.',
      )
    }
    return parsed.data
  } catch (error) {
    if (error instanceof NodeStatusError) {
      throw error
    }
    if (axios.isAxiosError(error) && error.response) {
      throw new NodeStatusError(
        'http',
        `Node replied HTTP ${error.response.status}`,
      )
    }
    const transport = describeTransportError(error, STATUS_TIMEOUT_MS)
    throw new NodeStatusError(transport.kind, transport.message)
  }
}
