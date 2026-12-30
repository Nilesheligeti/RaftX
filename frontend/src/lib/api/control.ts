import axios from 'axios'
import {
  CONTROL_ACTION_TIMEOUT_MS,
  CONTROL_STATUS_TIMEOUT_MS,
} from '@/config/env'
import {
  controlActionResultSchema,
  controlErrorSchema,
  controlStatusSchema,
} from '@/schemas/control'
import type {
  ControlActionResult,
  ControlActionRequest,
  ControlStatus,
} from '@/types/api'

export type ControlApiErrorKind =
  | 'network'
  | 'timeout'
  | 'http'
  | 'invalid-response'

/** Error raised by control API requests with a ready-to-show message. */
export class ControlApiError extends Error {
  readonly kind: ControlApiErrorKind
  readonly status: number | null

  constructor(
    kind: ControlApiErrorKind,
    message: string,
    status: number | null = null,
  ) {
    super(message)
    this.name = 'ControlApiError'
    this.kind = kind
    this.status = status
  }
}

/**
 * Control requests accept every HTTP status so the gateway's JSON error body
 * can be shown exactly (for example the quorum guard's 409 explanation).
 */
const controlClient = axios.create({
  validateStatus: () => true,
  responseType: 'text',
  headers: { Accept: 'application/json' },
})

function parseJson(body: unknown): unknown {
  if (typeof body !== 'string') {
    return body
  }
  const trimmed = body.trim()
  if (trimmed.length === 0) {
    return null
  }
  try {
    return JSON.parse(trimmed) as unknown
  } catch {
    return null
  }
}

function describeTransportError(error: unknown, timeoutMs: number): ControlApiError {
  if (
    axios.isAxiosError(error) &&
    (error.code === 'ECONNABORTED' || error.code === 'ETIMEDOUT')
  ) {
    return new ControlApiError(
      'timeout',
      `Control API did not reply within ${timeoutMs} ms.`,
    )
  }
  return new ControlApiError(
    'network',
    'Control API is unreachable. Start the supervised cluster so node controls are available.',
  )
}

function describeHttpError(status: number, body: unknown): ControlApiError {
  const extracted = extractErrorMessage(body)
  return new ControlApiError(
    'http',
    extracted ?? `Control API replied HTTP ${status}.`,
    status,
  )
}

export function extractErrorMessage(body: unknown): string | null {
  const parsed = parseJson(body)
  const result = controlErrorSchema.safeParse(parsed)
  if (result.success && result.data.error.trim().length > 0) {
    return result.data.error
  }
  return null
}

/** GET /control/status on the managing gateway. */
export async function fetchControlStatus(
  controlUrl: string,
): Promise<ControlStatus> {
  let response
  try {
    response = await controlClient.get<unknown>('/control/status', {
      baseURL: controlUrl,
      timeout: CONTROL_STATUS_TIMEOUT_MS,
      headers: { 'Cache-Control': 'no-cache' },
    })
  } catch (error) {
    throw describeTransportError(error, CONTROL_STATUS_TIMEOUT_MS)
  }

  if (response.status !== 200) {
    throw describeHttpError(response.status, response.data)
  }
  const parsed = controlStatusSchema.safeParse(parseJson(response.data))
  if (!parsed.success) {
    throw new ControlApiError(
      'invalid-response',
      'Unexpected control status reply: the payload does not match the gateway contract.',
    )
  }
  return parsed.data
}

function actionPath(request: ControlActionRequest): string {
  switch (request.type) {
    case 'stop':
      return `/nodes/${request.nodeId}/stop`
    case 'restart':
      return `/nodes/${request.nodeId}/restart`
    case 'leader-failure':
      return '/control/leader-failure'
  }
}

/** POST a lifecycle action. The gateway enforces the same guards as the UI. */
export async function runControlAction(
  controlUrl: string,
  request: ControlActionRequest,
): Promise<ControlActionResult> {
  let response
  try {
    response = await controlClient.post<unknown>(actionPath(request), undefined, {
      baseURL: controlUrl,
      timeout: CONTROL_ACTION_TIMEOUT_MS,
    })
  } catch (error) {
    throw describeTransportError(error, CONTROL_ACTION_TIMEOUT_MS)
  }

  if (response.status < 200 || response.status >= 300) {
    throw describeHttpError(response.status, response.data)
  }
  const parsed = controlActionResultSchema.safeParse(parseJson(response.data))
  if (!parsed.success) {
    throw new ControlApiError(
      'invalid-response',
      'Unexpected control action reply: the payload does not match the gateway contract.',
      response.status,
    )
  }
  return parsed.data
}
