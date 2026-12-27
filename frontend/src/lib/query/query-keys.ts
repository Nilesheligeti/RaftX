/** Central query keys so invalidation is predictable. */
export const queryKeys = {
  status: {
    all: ['status'] as const,
    node: (nodeId: number) => ['status', 'node', nodeId] as const,
  },
} as const
