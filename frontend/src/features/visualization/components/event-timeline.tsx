'use client'

import { useEffect, useMemo, useRef, useState } from 'react'
import {
  Activity,
  ArrowDown,
  ArrowLeftRight,
  ArrowUp,
  CircleCheck,
  CircleX,
  Clock,
  Crown,
  Database,
  Download,
  GitCommitHorizontal,
  Inbox,
  ListChecks,
  RefreshCw,
  Send,
  Server,
  Timer,
  TriangleAlert,
  Upload,
  Vote,
  type LucideIcon,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card'
import { formatCount } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { RaftEventType } from '@/types/api'
import {
  eventCategory,
  presentEvent,
  type EventCategory,
  type EventTone,
} from '../lib/event-view'
import type { TimelineEvent } from '../hooks/use-consensus-events'

type EventFilter = 'all' | 'elections' | 'replication' | 'commit' | 'lifecycle'

const FILTERS: {
  id: EventFilter
  label: string
  matches: (category: EventCategory) => boolean
}[] = [
  { id: 'all', label: 'All events', matches: () => true },
  {
    id: 'elections',
    label: 'Elections & votes',
    matches: (category) => category === 'election' || category === 'vote',
  },
  {
    id: 'replication',
    label: 'AppendEntries & sync',
    matches: (category) => category === 'replication',
  },
  {
    id: 'commit',
    label: 'Commit',
    matches: (category) => category === 'commit',
  },
  {
    id: 'lifecycle',
    label: 'Lifecycle',
    matches: (category) => category === 'lifecycle',
  },
]

const toneIconStyles: Record<EventTone, string> = {
  neutral: 'border-border bg-muted/50 text-muted-foreground',
  info: 'border-info/25 bg-info/10 text-info',
  success: 'border-success/25 bg-success/10 text-success',
  warning: 'border-warning/30 bg-warning/10 text-warning',
  danger: 'border-danger/25 bg-danger/[0.07] text-danger',
}

const toneRowStyles: Record<EventTone, string> = {
  neutral: 'border-border/70 bg-background/35',
  info: 'border-info/15 bg-info/[0.025]',
  success: 'border-success/20 bg-success/[0.025]',
  warning: 'border-warning/20 bg-warning/[0.025]',
  danger: 'border-danger/20 bg-danger/[0.025]',
}

function iconForType(type: RaftEventType): LucideIcon {
  switch (type) {
    case 'NODE_STARTED':
      return Server
    case 'ELECTION_TIMEOUT':
      return Timer
    case 'ELECTION_STARTED':
      return Vote
    case 'VOTE_REQUEST_SENT':
      return Send
    case 'VOTE_REQUEST_RESPONSE':
      return Inbox
    case 'VOTE_COUNT_UPDATED':
      return ListChecks
    case 'ELECTION_FAILED':
      return CircleX
    case 'LEADER_ELECTED':
      return Crown
    case 'LEADER_STEPPED_DOWN':
      return TriangleAlert
    case 'APPEND_ENTRIES_SENT':
      return Upload
    case 'APPEND_ENTRIES_RECEIVED':
      return Download
    case 'APPEND_ENTRIES_RESPONSE':
      return ArrowLeftRight
    case 'LOG_REPLICATION_PROGRESS':
      return ArrowUp
    case 'FOLLOWER_LOG_SYNCED':
      return RefreshCw
    case 'COMMIT_INDEX_ADVANCED':
      return GitCommitHorizontal
    case 'SNAPSHOT_SENT':
      return Database
    case 'SNAPSHOT_INSTALLED':
      return CircleCheck
    default:
      return Activity
  }
}

function formatEventTime(timestampMs: number): string {
  const date = new Date(timestampMs)
  const hours = String(date.getHours()).padStart(2, '0')
  const minutes = String(date.getMinutes()).padStart(2, '0')
  const seconds = String(date.getSeconds()).padStart(2, '0')
  const millis = String(date.getMilliseconds()).padStart(3, '0')
  return `${hours}:${minutes}:${seconds}.${millis}`
}

function EventTimelineEmpty({
  isLoading,
  hasEvents,
}: {
  isLoading: boolean
  hasEvents: boolean
}) {
  return (
    <div
      role="status"
      aria-live="polite"
      className="flex min-h-[180px] flex-col items-center justify-center gap-2 px-6 py-10 text-center"
    >
      <span className="flex size-9 items-center justify-center rounded-xl border border-border bg-muted/40 text-muted-foreground">
        <Clock className="size-4" aria-hidden="true" />
      </span>
      <p className="text-[13px] font-medium text-foreground">
        {isLoading
          ? 'Waiting for the first event journal'
          : hasEvents
            ? 'No events match this filter'
            : 'No consensus events reported yet'}
      </p>
      <p className="max-w-lg text-xs leading-relaxed text-muted-foreground">
        {isLoading
          ? 'Each node includes its real in-memory Raft event journal in the /status reply. The timeline fills as soon as the first node answers.'
          : hasEvents
            ? 'Choose another filter to see the rest of the chronological journal.'
            : 'Events appear here when a node reports an election timeout, vote, leader change, AppendEntries RPC, replication progress, commit advance or snapshot. Nothing is simulated.'}
      </p>
    </div>
  )
}

export function EventTimeline({
  events,
  isLoading,
}: {
  events: TimelineEvent[]
  isLoading: boolean
}) {
  const [filter, setFilter] = useState<EventFilter>('all')
  const [followLive, setFollowLive] = useState(true)
  const scrollRef = useRef<HTMLDivElement>(null)

  const rows = useMemo(
    () =>
      events.map((event) => ({
        event,
        category: eventCategory(event.type),
        view: presentEvent(event),
      })),
    [events],
  )

  const counts = useMemo(() => {
    const result: Record<EventFilter, number> = {
      all: rows.length,
      elections: 0,
      replication: 0,
      commit: 0,
      lifecycle: 0,
    }
    for (const row of rows) {
      for (const option of FILTERS) {
        if (option.id !== 'all' && option.matches(row.category)) {
          result[option.id]++
        }
      }
    }
    return result
  }, [rows])

  const filteredRows = useMemo(() => {
    const activeFilter = FILTERS.find((option) => option.id === filter)
    if (!activeFilter || filter === 'all') {
      return rows
    }
    return rows.filter((row) => activeFilter.matches(row.category))
  }, [filter, rows])

  const lastEventKey = filteredRows[filteredRows.length - 1]?.event.key ?? ''

  useEffect(() => {
    if (!followLive) {
      return
    }
    const element = scrollRef.current
    if (element) {
      element.scrollTop = element.scrollHeight
    }
  }, [filter, followLive, lastEventKey])

  const handleScroll = () => {
    const element = scrollRef.current
    if (!element) {
      return
    }
    const distanceFromBottom =
      element.scrollHeight - element.scrollTop - element.clientHeight
    const nearBottom = distanceFromBottom <= 40
    if (nearBottom !== followLive) {
      setFollowLive(nearBottom)
    }
  }

  const selectFilter = (next: EventFilter) => {
    setFilter(next)
    setFollowLive(true)
  }

  return (
    <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
      <CardHeader className="gap-3 border-b border-border px-5 py-4">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0">
            <CardTitle className="text-sm font-semibold">
              Consensus event timeline
            </CardTitle>
            <CardDescription className="mt-1 max-w-3xl text-xs leading-relaxed">
              Real Raft events from every node&apos;s event journal, oldest
              first. Events arrive in the existing one-second /status poll,
              in the order each node emitted them.
            </CardDescription>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            <span className="font-mono text-[11px] tabular-nums text-muted-foreground">
              {formatCount(events.length)}{' '}
              {events.length === 1 ? 'event' : 'events'}
            </span>
            <Button
              type="button"
              variant="outline"
              size="sm"
              className={cn(
                'h-7 gap-1.5 px-2.5 text-[11px]',
                followLive && 'border-primary/40 bg-primary/[0.06]',
              )}
              aria-pressed={followLive}
              disabled={filteredRows.length === 0}
              onClick={() => setFollowLive((value) => !value)}
            >
              <ArrowDown className="size-3" aria-hidden="true" />
              {followLive ? 'Following latest' : 'Follow latest'}
            </Button>
          </div>
        </div>

        <div
          role="group"
          aria-label="Filter consensus events"
          className="flex flex-wrap items-center gap-1.5"
        >
          {FILTERS.map((option) => {
            const active = option.id === filter
            return (
              <button
                key={option.id}
                type="button"
                aria-pressed={active}
                onClick={() => selectFilter(option.id)}
                className={cn(
                  'inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-[11px] transition-colors outline-none focus-visible:ring-2 focus-visible:ring-ring/50',
                  active
                    ? 'border-primary/45 bg-primary/10 text-foreground'
                    : 'border-border bg-background/40 text-muted-foreground hover:text-foreground',
                )}
              >
                {option.label}
                <span className="font-mono text-[10px] tabular-nums text-muted-foreground">
                  {formatCount(counts[option.id])}
                </span>
              </button>
            )
          })}
        </div>
      </CardHeader>

      <CardContent className="p-0">
        {filteredRows.length === 0 ? (
          <EventTimelineEmpty
            isLoading={isLoading}
            hasEvents={events.length > 0}
          />
        ) : (
          <div
            ref={scrollRef}
            onScroll={handleScroll}
            tabIndex={0}
            role="region"
            aria-label="Consensus events, oldest first"
            className="max-h-[470px] overflow-y-auto px-5 py-4 outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-ring/40"
          >
            <ol className="space-y-2.5">
              {filteredRows.map(({ event, view }) => {
                const Icon = iconForType(event.type)
                return (
                  <li
                    key={event.key}
                    className={cn(
                      'flex items-start gap-3 rounded-xl border px-3 py-2.5',
                      toneRowStyles[view.tone],
                    )}
                  >
                    <span
                      className={cn(
                        'mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-lg border',
                        toneIconStyles[view.tone],
                      )}
                      aria-hidden="true"
                    >
                      <Icon className="size-3.5" />
                    </span>

                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
                        <p className="text-[12px] font-medium text-foreground">
                          {view.title}
                        </p>
                        <span className="rounded-full border border-border/80 bg-background/60 px-2 py-0.5 font-mono text-[9px] font-semibold uppercase tracking-wider text-muted-foreground">
                          Node {event.nodeId}
                        </span>
                        <span className="font-mono text-[10px] text-muted-foreground">
                          Term {formatCount(event.term)}
                        </span>
                        <span className="ml-auto shrink-0 font-mono text-[10px] tabular-nums text-muted-foreground">
                          #{formatCount(event.seq)}
                        </span>
                        <time
                          dateTime={new Date(event.timestampMs).toISOString()}
                          className="shrink-0 font-mono text-[10px] tabular-nums text-muted-foreground"
                        >
                          {formatEventTime(event.timestampMs)}
                        </time>
                      </div>
                      <p className="mt-1 text-[11px] leading-relaxed break-words text-muted-foreground">
                        {view.detail}
                      </p>
                    </div>
                  </li>
                )
              })}
            </ol>
          </div>
        )}

        <p className="border-t border-border px-5 py-3 text-[11px] leading-relaxed text-muted-foreground">
          Chronological order is by each event&apos;s node timestamp; ties use
          node id and sequence. Entry-carrying AppendEntries and every election,
          role, replication and commit change are always journaled. Steady-state
          empty heartbeats are journaled on first contact, failure, recovery or a
          heartbeat gap. Events already received remain visible if a node later
          disconnects.
        </p>
      </CardContent>
    </Card>
  )
}
