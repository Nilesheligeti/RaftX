'use client'

import { useMemo, useState } from 'react'
import { toast } from 'sonner'
import {
  Activity,
  CircleAlert,
  CircleCheck,
  Crown,
  Loader2,
  ShieldAlert,
  TriangleAlert,
  WifiOff,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card'
import { formatClock, formatCount } from '@/lib/format'
import { cn } from '@/lib/utils'
import type {
  ControlActionResult,
  ControlActionRequest,
  ControlNodeState,
} from '@/types/api'
import type { ClusterView } from '@/types/cluster'
import type { TimelineEvent } from '../hooks/use-consensus-events'
import { controlErrorMessage } from '../hooks/use-node-control'
import {
  deriveClusterHealth,
  deriveLatestElection,
  derivePeerSync,
  type ClusterHealthLevel,
} from '../lib/cluster-health'
import {
  leaderFailureAvailability,
  supervisorStateOf,
  type ControlUiState,
} from '../lib/control-availability'
import { ControlConfirmDialog } from './control-confirm-dialog'

const levelStyle: Record<
  ClusterHealthLevel,
  { badge: string; bar: string; icon: typeof CircleCheck }
> = {
  unconfigured: {
    badge: 'border-border bg-muted/40 text-muted-foreground',
    bar: 'bg-muted-foreground/40',
    icon: CircleAlert,
  },
  checking: {
    badge: 'border-info/25 bg-info/10 text-info',
    bar: 'bg-info',
    icon: Loader2,
  },
  healthy: {
    badge: 'border-success/25 bg-success/10 text-success',
    bar: 'bg-success',
    icon: CircleCheck,
  },
  degraded: {
    badge: 'border-warning/30 bg-warning/10 text-warning',
    bar: 'bg-warning',
    icon: TriangleAlert,
  },
  warning: {
    badge: 'border-warning/30 bg-warning/10 text-warning',
    bar: 'bg-warning',
    icon: TriangleAlert,
  },
  critical: {
    badge: 'border-danger/25 bg-danger/10 text-danger',
    bar: 'bg-danger',
    icon: WifiOff,
  },
}

function supervisorStateLabel(state: ControlNodeState): string {
  switch (state) {
    case 'RUNNING':
      return 'Running'
    case 'STARTING':
      return 'Starting'
    case 'STOPPED':
      return 'Stopped'
    case 'STOPPING':
      return 'Stopping'
    case 'CRASHED':
      return 'Not running'
  }
}

function sectionLabel(text: string) {
  return (
    <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
      {text}
    </p>
  )
}

export function ClusterHealthPanel({
  cluster,
  events,
  now,
  control,
  onRunAction,
}: {
  cluster: ClusterView
  events: TimelineEvent[]
  now: number | null
  control: ControlUiState
  onRunAction: (request: ControlActionRequest) => Promise<ControlActionResult>
}) {
  const [dialogOpen, setDialogOpen] = useState(false)
  const [pending, setPending] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)

  const health = useMemo(() => deriveClusterHealth(cluster), [cluster])
  const peerSync = useMemo(() => derivePeerSync(cluster), [cluster])
  const latestElection = useMemo(
    () => deriveLatestElection(events),
    [events],
  )
  const leaderFailure = leaderFailureAvailability(cluster, control)
  const style = levelStyle[health.level]
  const HealthIcon = style.icon
  const recentElection =
    latestElection !== null &&
    now !== null &&
    Math.abs(now - latestElection.timestampMs) < 60_000
  const syncingPeers = Array.from(peerSync.values()).filter(
    (peer) => peer.state === 'syncing',
  )
  const disconnectedPeers = Array.from(peerSync.values()).filter(
    (peer) => peer.state === 'disconnected',
  )
  const syncSummary =
    peerSync.size === 0
      ? null
      : syncingPeers.length > 0
        ? `${syncingPeers.length} ${syncingPeers.length === 1 ? 'follower is' : 'followers are'} receiving missing log entries.`
        : disconnectedPeers.length > 0
          ? `${disconnectedPeers.length} ${disconnectedPeers.length === 1 ? 'follower is' : 'followers are'} disconnected; missing entries replicate after reconnection.`
          : Array.from(peerSync.values()).every(
                (peer) => peer.state === 'in_sync',
              )
            ? 'All connected followers are in sync with the leader.'
            : 'Waiting for the leader to report follower replication progress.'

  const confirmLeaderFailure = async () => {
    setPending(true)
    setActionError(null)
    try {
      const result = await onRunAction({ type: 'leader-failure' })
      toast.success(result.message)
      setDialogOpen(false)
    } catch (error) {
      const message = controlErrorMessage(error)
      setActionError(message)
      toast.error(message)
    } finally {
      setPending(false)
    }
  }

  return (
    <>
      <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
        <CardHeader className="border-b border-border px-5 py-4">
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-2">
                <CardTitle className="flex items-center gap-1.5 text-sm font-semibold">
                  <Activity
                    className="size-4 text-muted-foreground"
                    aria-hidden="true"
                  />
                  Cluster health
                </CardTitle>
                <span
                  className={cn(
                    'inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[10px] font-semibold uppercase tracking-wider',
                    style.badge,
                  )}
                >
                  <HealthIcon
                    className={cn(
                      'size-3',
                      health.level === 'checking' && 'animate-spin',
                    )}
                    aria-hidden="true"
                  />
                  {health.label}
                </span>
              </div>
              <CardDescription className="mt-1.5 text-xs leading-relaxed text-foreground/80">
                {health.summary}
              </CardDescription>
            </div>
            <div className="shrink-0 text-right">
              <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                Quorum
              </p>
              <p className="mt-1 font-mono text-xs text-foreground">
                {health.reachableCount} / {health.totalCount} reachable
              </p>
              <p
                className={cn(
                  'mt-0.5 text-[11px]',
                  health.quorumMet ? 'text-success' : 'text-danger',
                )}
              >
                {health.quorumMet
                  ? `Quorum met (${health.quorum} required)`
                  : `Quorum not met (${health.quorum} required)`}
              </p>
            </div>
          </div>
        </CardHeader>

        <CardContent className="grid gap-5 p-5 md:grid-cols-3">
          <section aria-label="Quorum and availability" className="min-w-0">
            {sectionLabel('Quorum and availability')}
            <div className="mt-2.5 h-1.5 overflow-hidden rounded-full bg-muted">
              <div
                className={cn('h-full rounded-full transition-[width]', style.bar)}
                style={{
                  width:
                    health.totalCount > 0
                      ? `${Math.round(
                          (health.reachableCount / health.totalCount) * 100,
                        )}%`
                      : '0%',
                }}
              />
            </div>
            <ul className="mt-3 flex flex-wrap gap-1.5">
              {cluster.nodes.map((node) => {
                const supervisorState = supervisorStateOf(control, node.id)
                const label = node.status
                  ? node.status.role === 'LEADER'
                    ? 'Leader'
                    : node.status.role === 'FOLLOWER'
                      ? 'Follower'
                      : 'Candidate'
                  : supervisorState
                    ? supervisorStateLabel(supervisorState)
                    : 'No reply'
                const dotColor = node.status
                  ? node.status.role === 'LEADER'
                    ? 'bg-success'
                    : node.status.role === 'FOLLOWER'
                      ? 'bg-info'
                      : 'bg-warning'
                  : supervisorState === 'STOPPED' ||
                      supervisorState === 'CRASHED'
                    ? 'bg-muted-foreground/50'
                    : 'bg-danger'
                return (
                  <li
                    key={node.id}
                    className="inline-flex items-center gap-1.5 rounded-full border border-border/70 bg-background/40 px-2 py-0.5 text-[10px] text-muted-foreground"
                  >
                    <span
                      className={cn('size-1.5 rounded-full', dotColor)}
                      aria-hidden="true"
                    />
                    <span className="font-medium text-foreground">
                      Node {node.id}
                    </span>
                    <span>{label}</span>
                  </li>
                )
              })}
            </ul>
          </section>

          <section aria-label="Leadership and elections" className="min-w-0">
            {sectionLabel('Leadership and elections')}
            <div className="mt-2.5 flex items-start gap-2">
              <span
                className={cn(
                  'mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-lg border',
                  cluster.leader
                    ? 'border-success/25 bg-success/10 text-success'
                    : 'border-border bg-muted/40 text-muted-foreground',
                )}
              >
                <Crown className="size-3.5" aria-hidden="true" />
              </span>
              <div className="min-w-0">
                <p className="text-[13px] font-medium text-foreground">
                  {cluster.leader?.status
                    ? `Node ${cluster.leader.id} leads at term ${formatCount(cluster.leader.status.currentTerm)}`
                    : cluster.hasSplitLeaders
                      ? `${cluster.leaders.length} nodes report LEADER`
                      : 'No single leader reported'}
                </p>
                <p className="mt-0.5 text-[11px] leading-relaxed text-muted-foreground">
                  Followers start an election automatically when heartbeats stop.
                </p>
              </div>
            </div>

            <div className="mt-3 rounded-lg border border-border/70 bg-background/40 px-3 py-2">
              <div className="flex items-center justify-between gap-2">
                <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                  Latest election
                </p>
                {recentElection && (
                  <span className="rounded-full border border-success/25 bg-success/10 px-1.5 py-0.5 text-[9px] font-semibold uppercase tracking-wider text-success">
                    Recent
                  </span>
                )}
              </div>
              {latestElection ? (
                <>
                  <p className="mt-1 text-xs font-medium text-foreground">
                    Node {latestElection.leaderId} won term{' '}
                    {formatCount(latestElection.term)}
                    {latestElection.votes !== null &&
                    latestElection.quorum !== null
                      ? ` with ${formatCount(latestElection.votes)}/${formatCount(latestElection.quorum)} votes`
                      : ''}
                  </p>
                  <p className="mt-0.5 text-[11px] text-muted-foreground">
                    {recentElection
                      ? 'Automatic reelection recorded at '
                      : 'Observed at '}
                    {formatClock(latestElection.timestampMs)}
                  </p>
                </>
              ) : (
                <p className="mt-1 text-[11px] leading-relaxed text-muted-foreground">
                  No LEADER_ELECTED event in the current node journals yet.
                </p>
              )}
            </div>
          </section>

          <section aria-label="Log synchronization" className="min-w-0">
            {sectionLabel('Log synchronization')}
            {cluster.hasSplitLeaders ? (
              <p className="mt-2.5 text-[11px] leading-relaxed text-muted-foreground">
                Multiple leaders are reported, so follower synchronization cannot be computed.
              </p>
            ) : !cluster.leader?.status ? (
              <p className="mt-2.5 text-[11px] leading-relaxed text-muted-foreground">
                Followers &apos; replication progress appears once a single leader is reported.
              </p>
            ) : peerSync.size === 0 ? (
              <p className="mt-2.5 text-[11px] leading-relaxed text-muted-foreground">
                The leader reports no follower peers.
              </p>
            ) : (
              <>
                {syncSummary && (
                  <p className="mt-2.5 text-[11px] leading-relaxed text-muted-foreground">
                    {syncSummary}
                  </p>
                )}
                <ul className="mt-2 space-y-2">
                  {Array.from(peerSync.values()).map((sync) => {
                    const stateLabel =
                      sync.state === 'syncing'
                        ? `Syncing ${formatCount(sync.lag ?? 0)} missing`
                        : sync.state === 'in_sync'
                          ? 'In sync'
                          : sync.state === 'disconnected'
                            ? 'No reply'
                            : 'Pending'
                    return (
                      <li
                        key={sync.nodeId}
                        className="rounded-lg border border-border/70 bg-background/40 px-3 py-2"
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="font-mono text-[11px] font-medium text-foreground">
                            Node {sync.nodeId}
                          </span>
                          <span
                            className={cn(
                              'text-[10px] font-medium',
                              sync.state === 'syncing'
                                ? 'text-warning'
                                : sync.state === 'in_sync'
                                  ? 'text-success'
                                  : sync.state === 'disconnected'
                                    ? 'text-danger'
                                    : 'text-muted-foreground',
                            )}
                          >
                            {stateLabel}
                          </span>
                        </div>
                        {sync.state === 'syncing' && (
                          <>
                            <div className="mt-1.5 h-1.5 overflow-hidden rounded-full bg-muted">
                              <div
                                className="h-full rounded-full bg-warning transition-[width]"
                                style={{
                                  width: `${Math.round((sync.progress ?? 0) * 100)}%`,
                                }}
                              />
                            </div>
                            <p className="mt-1 font-mono text-[10px] text-muted-foreground">
                              match {sync.matchIndex === null ? '-' : formatCount(sync.matchIndex)}{' '}
                              of {formatCount(sync.leaderLastLogIndex)} -{' '}
                              {formatCount(sync.lag ?? 0)} missing{' '}
                              {(sync.lag ?? 0) === 1 ? 'entry' : 'entries'}
                            </p>
                          </>
                        )}
                        {sync.state === 'in_sync' && (
                          <p className="mt-1 font-mono text-[10px] text-muted-foreground">
                            match {sync.matchIndex === null ? '-' : formatCount(sync.matchIndex)}{' '}
                            / leader log {formatCount(sync.leaderLastLogIndex)}
                          </p>
                        )}
                        {sync.state === 'disconnected' && (
                          <p className="mt-1 text-[10px] leading-relaxed text-muted-foreground">
                            Node has not answered the latest poll; missing entries replicate after reconnection.
                          </p>
                        )}
                        {sync.state === 'unknown' && (
                          <p className="mt-1 text-[10px] text-muted-foreground">
                            Leader has not reported a match index yet.
                          </p>
                        )}
                      </li>
                    )
                  })}
                </ul>
              </>
            )}
          </section>
        </CardContent>

        <div className="flex flex-wrap items-center justify-between gap-3 border-t border-border px-5 py-4">
          <div className="min-w-0 max-w-xl">
            <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
              Controlled leader failure
            </p>
            <p className="mt-1 text-xs leading-relaxed text-muted-foreground">
              Stops the single current leader process through the gateway
              supervisor. The remaining majority keeps quorum and elects a new
              leader automatically. Leader data on disk is preserved.
            </p>
          </div>
          <div className="flex max-w-sm flex-col items-start gap-1.5 sm:items-end">
            <Button
              type="button"
              variant="destructive"
              size="sm"
              disabled={!leaderFailure.allowed}
              title={
                leaderFailure.reason ??
                'Stop the current leader and let the remaining nodes elect a new leader'
              }
              onClick={() => {
                setActionError(null)
                setDialogOpen(true)
              }}
            >
              <ShieldAlert className="size-3.5" aria-hidden="true" />
              Simulate leader failure
            </Button>
            {!leaderFailure.allowed && leaderFailure.reason && (
              <p className="text-[11px] leading-relaxed text-muted-foreground sm:text-right">
                {leaderFailure.reason}
              </p>
            )}
          </div>
        </div>
      </Card>

      <ControlConfirmDialog
        open={dialogOpen}
        onOpenChange={(open) => {
          setDialogOpen(open)
          if (!open) {
            setActionError(null)
          }
        }}
        title={`Stop leader Node ${cluster.leader?.id ?? '?'}?`}
        description={
          <>
            <span className="block">
              This immediately stops the current leader
              {cluster.leader?.status
                ? ` Node ${cluster.leader.id} at term ${cluster.leader.status.currentTerm}`
                : ''}
              . The other nodes keep quorum and elect a new leader automatically;
              writes may fail briefly during the election.
            </span>
            <span className="mt-2 block">
              Persistent data on disk is preserved. Restart the stopped node
              afterwards to rejoin and synchronize any entries it missed.
            </span>
          </>
        }
        confirmLabel="Simulate leader failure"
        pendingLabel="Stopping leader..."
        pending={pending}
        error={actionError}
        onConfirm={() => {
          void confirmLeaderFailure()
        }}
        variant="destructive"
        icon={TriangleAlert}
      />
    </>
  )
}
