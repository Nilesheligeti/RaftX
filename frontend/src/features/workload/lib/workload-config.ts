export type WorkloadProfileId = 'banking' | 'ecommerce' | 'cache' | 'session'

export interface WorkloadConfig {
  profileId: WorkloadProfileId
  /** Total workload operations to attempt (setup requests are extra). */
  operationCount: number
  /** Number of concurrent simulated clients. */
  concurrentClients: number
}

export const DEFAULT_WORKLOAD_CONFIG: WorkloadConfig = {
  profileId: 'ecommerce',
  operationCount: 50,
  concurrentClients: 4,
}

export const MIN_OPERATION_COUNT = 1
export const MAX_OPERATION_COUNT = 2000
export const MIN_CONCURRENT_CLIENTS = 1
export const MAX_CONCURRENT_CLIENTS = 32

export function validateWorkloadConfig(config: WorkloadConfig): string | null {
  if (
    !Number.isInteger(config.operationCount) ||
    config.operationCount < MIN_OPERATION_COUNT ||
    config.operationCount > MAX_OPERATION_COUNT
  ) {
    return `Operation count must be an integer between ${MIN_OPERATION_COUNT} and ${MAX_OPERATION_COUNT}.`
  }
  if (
    !Number.isInteger(config.concurrentClients) ||
    config.concurrentClients < MIN_CONCURRENT_CLIENTS ||
    config.concurrentClients > MAX_CONCURRENT_CLIENTS
  ) {
    return `Concurrent clients must be an integer between ${MIN_CONCURRENT_CLIENTS} and ${MAX_CONCURRENT_CLIENTS}.`
  }
  return null
}
