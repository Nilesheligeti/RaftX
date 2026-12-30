import type { WorkloadProfileId } from './workload-config'

export type WorkloadMethod = 'GET' | 'POST' | 'PUT' | 'DELETE'

export interface WorkloadRequest {
  method: WorkloadMethod
  path: string
  body?: unknown
}

export interface WorkloadSetupRequest {
  description: string
  request: WorkloadRequest
}

export interface WorkloadProfileSetup {
  requests: WorkloadSetupRequest[]
  shared: Record<string, unknown>
}

export interface WorkloadOperation {
  type: string
  target: string
  description: string
  request: WorkloadRequest
}

export interface WorkloadOperationContext {
  runId: string
  shared: Record<string, unknown>
  clientId: number
  /** Per-client operation counter (starts at 0 for each client). */
  step: number
  /** Global operation index (0..operationCount-1). */
  opIndex: number
}

export interface WorkloadProfileDefinition {
  id: WorkloadProfileId
  label: string
  description: string
  namespace: string
  operations: string[]
  createSetup: (runId: string, concurrentClients: number) => WorkloadProfileSetup
  nextOperation: (context: WorkloadOperationContext) => WorkloadOperation
}

function pathSegment(value: string): string {
  return encodeURIComponent(value)
}

function randomBankAccountId(): number {
  return 100_000_000 + Math.floor(Math.random() * 800_000_000)
}

interface ProductRef {
  productId: string
  price: number
}

const bankingProfile: WorkloadProfileDefinition = {
  id: 'banking',
  label: 'Banking transactions',
  description:
    'Creates two isolated accounts and runs deposits, withdrawals, transfers and balance checks through the /bank APIs. A transfer is two consecutive replicated writes, so it is not atomic.',
  namespace: 'bank:account:<id>',
  operations: ['deposit', 'withdraw', 'transfer', 'balance'],
  createSetup: () => {
    const accountA = randomBankAccountId()
    const accountB = accountA + 1
    return {
      requests: [
        {
          description: `create account ${accountA}`,
          request: {
            method: 'POST',
            path: '/bank/create-account',
            body: { accountId: accountA, initialBalance: 1_000_000 },
          },
        },
        {
          description: `create account ${accountB}`,
          request: {
            method: 'POST',
            path: '/bank/create-account',
            body: { accountId: accountB, initialBalance: 0 },
          },
        },
      ],
      shared: { accountA, accountB },
    }
  },
  nextOperation: (context) => {
    const accountA = context.shared.accountA as number
    const accountB = context.shared.accountB as number
    switch (context.step % 6) {
      case 0:
        return {
          type: 'deposit',
          target: `account ${accountA}`,
          description: `deposit 10 into account ${accountA}`,
          request: {
            method: 'POST',
            path: '/bank/deposit',
            body: { accountId: accountA, amount: 10 },
          },
        }
      case 1:
        return {
          type: 'balance',
          target: `account ${accountA}`,
          description: `check balance of account ${accountA}`,
          request: {
            method: 'GET',
            path: `/bank/balance?accountId=${accountA}`,
          },
        }
      case 2:
        return {
          type: 'withdraw',
          target: `account ${accountA}`,
          description: `withdraw 5 from account ${accountA}`,
          request: {
            method: 'POST',
            path: '/bank/withdraw',
            body: { accountId: accountA, amount: 5 },
          },
        }
      case 3:
        return {
          type: 'transfer',
          target: `account ${accountA} -> ${accountB}`,
          description: `transfer 5 from account ${accountA} to ${accountB}`,
          request: {
            method: 'POST',
            path: '/bank/transfer',
            body: { fromAccountId: accountA, toAccountId: accountB, amount: 5 },
          },
        }
      case 4:
        return {
          type: 'balance',
          target: `account ${accountB}`,
          description: `check balance of account ${accountB}`,
          request: {
            method: 'GET',
            path: `/bank/balance?accountId=${accountB}`,
          },
        }
      default:
        return {
          type: 'withdraw',
          target: `account ${accountB}`,
          description: `withdraw 5 from account ${accountB}`,
          request: {
            method: 'POST',
            path: '/bank/withdraw',
            body: { accountId: accountB, amount: 5 },
          },
        }
    }
  },
}

const ecommerceProfile: WorkloadProfileDefinition = {
  id: 'ecommerce',
  label: 'E-commerce inventory',
  description:
    'Creates isolated products and runs purchases, stock updates, availability checks and product reads. A purchase validates stock and deducts it in one replicated command.',
  namespace: 'ecommerce:product:<id>',
  operations: ['purchase', 'update stock', 'availability', 'get product'],
  createSetup: (runId) => {
    const products: ProductRef[] = Array.from({ length: 4 }, (_, index) => ({
      productId: `wl-${runId}-p${index}`,
      price: 10 + index * 5,
    }))
    return {
      requests: products.map((product, index) => ({
        description: `create product ${product.productId}`,
        request: {
          method: 'POST',
          path: '/ecommerce/products',
          body: {
            productId: product.productId,
            name: `Workload product ${index}`,
            price: product.price,
            stock: 1_000_000,
          },
        },
      })),
      shared: { products },
    }
  },
  nextOperation: (context) => {
    const products = context.shared.products as ProductRef[]
    const product = products[(context.opIndex + context.clientId) % products.length]
    if (!product) {
      throw new Error('No workload products were created')
    }
    const encoded = pathSegment(product.productId)
    switch (context.step % 5) {
      case 0:
        return {
          type: 'purchase',
          target: product.productId,
          description: `purchase 1 of ${product.productId}`,
          request: {
            method: 'POST',
            path: '/ecommerce/purchase',
            body: { productId: product.productId, quantity: 1 },
          },
        }
      case 1:
        return {
          type: 'availability',
          target: product.productId,
          description: `check availability of 2 x ${product.productId}`,
          request: {
            method: 'GET',
            path: `/ecommerce/products/${encoded}/availability?quantity=2`,
          },
        }
      case 2:
        return {
          type: 'update-stock',
          target: product.productId,
          description: `restock ${product.productId} by 5`,
          request: {
            method: 'POST',
            path: '/ecommerce/stock/update',
            body: { productId: product.productId, delta: 5 },
          },
        }
      case 3:
        return {
          type: 'purchase',
          target: product.productId,
          description: `purchase 2 of ${product.productId}`,
          request: {
            method: 'POST',
            path: '/ecommerce/purchase',
            body: { productId: product.productId, quantity: 2 },
          },
        }
      default:
        return {
          type: 'get-product',
          target: product.productId,
          description: `read product ${product.productId}`,
          request: {
            method: 'GET',
            path: `/ecommerce/products/${encoded}`,
          },
        }
    }
  },
}

const cacheProfile: WorkloadProfileDefinition = {
  id: 'cache',
  label: 'Distributed cache',
  description:
    'Runs insert, read, update and delete cycles on isolated cache keys. Entries include a TTL; the backend expires keys lazily with a replicated DELETE because the Raft state machine has no native TTL timer.',
  namespace: 'cache:<key>',
  operations: ['insert', 'read', 'update', 'delete'],
  createSetup: () => ({ requests: [], shared: {} }),
  nextOperation: (context) => {
    const slot = Math.floor(context.step / 5)
    const key = `wl-${context.runId}-c${context.clientId}-k${slot}`
    const encoded = pathSegment(key)
    const value = `value-${context.step}`
    switch (context.step % 5) {
      case 0:
        return {
          type: 'insert',
          target: key,
          description: `insert key ${key}`,
          request: {
            method: 'POST',
            path: '/cache/entries',
            body: { key, value, ttlMs: 300_000 },
          },
        }
      case 1:
        return {
          type: 'read',
          target: key,
          description: `read key ${key}`,
          request: { method: 'GET', path: `/cache/entries/${encoded}` },
        }
      case 2:
        return {
          type: 'update',
          target: key,
          description: `update key ${key}`,
          request: {
            method: 'PUT',
            path: `/cache/entries/${encoded}`,
            body: { value: `updated-${context.step}` },
          },
        }
      case 3:
        return {
          type: 'read',
          target: key,
          description: `read updated key ${key}`,
          request: { method: 'GET', path: `/cache/entries/${encoded}` },
        }
      default:
        return {
          type: 'delete',
          target: key,
          description: `delete key ${key}`,
          request: { method: 'DELETE', path: `/cache/entries/${encoded}` },
        }
    }
  },
}

const sessionProfile: WorkloadProfileDefinition = {
  id: 'session',
  label: 'User session management',
  description:
    'Creates, retrieves, updates, deletes and expires isolated sessions. TTL expiry is lazy through a replicated DELETE, and the explicit expire endpoint also removes the session through Raft.',
  namespace: 'session:<id>',
  operations: ['create', 'retrieve', 'update', 'expire', 'delete'],
  createSetup: () => ({ requests: [], shared: {} }),
  nextOperation: (context) => {
    const slot = Math.floor(context.step / 6)
    const sessionA = `wl-${context.runId}-c${context.clientId}-s${slot}-a`
    const sessionB = `wl-${context.runId}-c${context.clientId}-s${slot}-b`
    const encodedA = pathSegment(sessionA)
    const encodedB = pathSegment(sessionB)
    const userId = `user-${context.clientId}`
    switch (context.step % 6) {
      case 0:
        return {
          type: 'create',
          target: sessionA,
          description: `create session ${sessionA}`,
          request: {
            method: 'POST',
            path: '/sessions',
            body: {
              sessionId: sessionA,
              userId,
              data: `data-${context.step}`,
              ttlMs: 300_000,
            },
          },
        }
      case 1:
        return {
          type: 'retrieve',
          target: sessionA,
          description: `retrieve session ${sessionA}`,
          request: { method: 'GET', path: `/sessions/${encodedA}` },
        }
      case 2:
        return {
          type: 'update',
          target: sessionA,
          description: `update session ${sessionA}`,
          request: {
            method: 'PUT',
            path: `/sessions/${encodedA}`,
            body: { data: `updated-${context.step}`, ttlMs: 300_000 },
          },
        }
      case 3:
        return {
          type: 'create',
          target: sessionB,
          description: `create expiring session ${sessionB}`,
          request: {
            method: 'POST',
            path: '/sessions',
            body: {
              sessionId: sessionB,
              userId,
              data: `temp-${context.step}`,
              ttlMs: 300_000,
            },
          },
        }
      case 4:
        return {
          type: 'expire',
          target: sessionB,
          description: `expire session ${sessionB}`,
          request: { method: 'POST', path: `/sessions/${encodedB}/expire` },
        }
      default:
        return {
          type: 'delete',
          target: sessionA,
          description: `delete session ${sessionA}`,
          request: { method: 'DELETE', path: `/sessions/${encodedA}` },
        }
    }
  },
}

export const WORKLOAD_PROFILES: WorkloadProfileDefinition[] = [
  bankingProfile,
  ecommerceProfile,
  cacheProfile,
  sessionProfile,
]

export function getWorkloadProfile(id: WorkloadProfileId): WorkloadProfileDefinition {
  const profile = WORKLOAD_PROFILES.find((candidate) => candidate.id === id)
  if (!profile) {
    throw new Error(`Unknown workload profile: ${id}`)
  }
  return profile
}
