'use client'

import { useEffect, useState, useSyncExternalStore } from 'react'
import type { RaftEvent } from '@/types/api'
import type { ClusterNode } from '@/types/cluster'

export interface TimelineEvent extends RaftEvent {
  /** Identifies the node process that emitted this event. */
  bootId: string
  /** Stable key across polls and node restarts. */
  key: string
}

const MAX_TIMELINE_EVENTS = 1200

function compareEvents(a: TimelineEvent, b: TimelineEvent): number {
  if (a.timestampMs !== b.timestampMs) {
    return a.timestampMs - b.timestampMs
  }
  if (a.nodeId !== b.nodeId) {
    return a.nodeId - b.nodeId
  }
  return a.seq - b.seq
}

function createEventStore() {
  let events: TimelineEvent[] = []
  const seenKeys = new Set<string>()
  const listeners = new Set<() => void>()

  const ingest = (nodes: ClusterNode[]) => {
    const incoming: TimelineEvent[] = []
    for (const node of nodes) {
      const status = node.status
      if (!status) {
        continue
      }
      for (const event of status.events) {
        const key = `${status.bootId}:${event.nodeId}:${event.seq}`
        if (seenKeys.has(key)) {
          continue
        }
        seenKeys.add(key)
        incoming.push({
          ...event,
          bootId: status.bootId,
          key,
        })
      }
    }

    if (incoming.length === 0) {
      return
    }

    const next = [...events, ...incoming].sort(compareEvents)
    events =
      next.length > MAX_TIMELINE_EVENTS
        ? next.slice(next.length - MAX_TIMELINE_EVENTS)
        : next
    for (const listener of listeners) {
      listener()
    }
  }

  return {
    ingest,
    subscribe: (listener: () => void) => {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
    getSnapshot: () => events,
  }
}

/**
 * Collect the real event journals carried by each node's /status reply.
 * No extra request loop is introduced: this piggybacks on the existing
 * one-second useClusterStatus poll. Events already seen are kept even when
 * the node later disconnects, and bootId keeps sequences from a restarted
 * node process separate.
 */
export function useConsensusEvents(nodes: ClusterNode[]): TimelineEvent[] {
  const [store] = useState(createEventStore)

  useEffect(() => {
    store.ingest(nodes)
  }, [nodes, store])

  return useSyncExternalStore(
    store.subscribe,
    store.getSnapshot,
    store.getSnapshot,
  )
}
