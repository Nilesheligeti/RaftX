'use client'

import { useState } from 'react'
import { toast } from 'sonner'
import {
  AlertCircle,
  Crown,
  Loader2,
  Play,
  RotateCcw,
  Square,
  WifiOff,
} from 'lucide-react'
import { RoleBadge } from '@/components/shared/role-badge'
import { Button } from '@/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import {
  formatClock,
  formatCount,
  formatUptime,
  heartbeatView,
  nodeLabel,
} from '@/lib/format'
import { cn } from '@/lib/utils'
import type {
  ControlActionResult,
  ControlActionRequest,
  ControlNodeState,
} from '@/types/api'
import type { ClusterNode, ClusterView } from '@/types/cluster'
import { controlErrorMessage } from '../hooks/use-node-control'
import { resolveConnectionState } from '../lib/build-graph'
import {
  derivePeerSync,
  quorumSize,
  type PeerSyncInfo,
} from '../lib/cluster-health'
import {
  restartAvailability,
  stopAvailability,
  supervisorStateOf,
  type ControlUiState,
} from '../lib/control-availability'
import { ConnectionBadge } from './connection-badge'
import { ControlConfirmDialog } from './control-confirm-dialog'

function Field({
  label,
  value,
  title,
}: {
  label: string
  value: string
  title?: string
}) {
  return (
    <div className="min-w-0">
      <dt className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
        {label}
      </dt>
      <dd
        className="mt-1 font-mono text-[12px] break-words text-foreground"
        title={title}
      >
        {value}
      </dd>
    </div>
  )
}

function supervisorLabel(state: ControlNodeState): string {
  switch (state) {
    case 'STOPPED':
      return 'Stopped'
    case 'STARTING':
      return 'Starting'
    case 'RUNNING':
      return 'Running'
    case 'STOPPING':
      return 'Stopping'
    case 'CRASHED':
      return 'Not running'
  }
}

function InspectorSkeleton({ nodeId }: { nodeId: number }) {
  return (
    <div role="status" aria-live="polite">
      <div className="flex items-center gap-2 text-xs text-muted-foreground">
        <Loader2 className="size-3.5 animate-spin" aria-hidden="true" />
        Waiting for Node {nodeId} to answer the first status poll...
      </div>
      <div className="mt-4 grid grid-cols-2 gap-3">
        {Array.from({ length: 8 }).map((_, index) => (
          <div key={index} className="space-y-1.5">
            <Skeleton className="h-2.5 w-16" />
            <Skeleton className="h-4 w-12" />
          </div>
        ))}
      </div>
    </div>
  )
}

function DisconnectedDetails({
  node,
  supervisorState,
}: {
  node: ClusterNode
  supervisorState: ControlNodeState | null
}) {
  const stoppedBySupervisor = supervisorState === 'STOPPED'
  const crashed = supervisorState === 'CRASHED'

  return (
    <>
      <div className="flex items-start gap-3 rounded-lg border border-danger/25 bg-danger/[0.06] p-3.5">
        <WifiOff
          className="mt-0.5 size-4 shrink-0 text-danger"
          aria-hidden="true"
        />
        <div className="min-w-0">
          <p className="text-[13px] font-medium text-danger">
            Node {node.id} is disconnected
          </p>
          <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
            {stoppedBySupervisor
              ? 'The gateway supervisor stopped this node process. Its persistent data directory is preserved; start the node to rejoin and sync missed log entries.'
              : crashed
                ? 'The managed node process is not running. Persistent data on disk is preserved; start the node to launch a new process and rejoin the cluster.'
                : 'It did not answer the latest status poll. The node remains on the map while the console keeps retrying every second.'}
          </p>
          {!stoppedBySupervisor && (
            <p
              className="mt-2 font-mono text-[11px] break-words text-danger"
              title={node.error ?? undefined}
            >
              {node.error ?? 'No status reply'}
            </p>
          )}
        </div>
      </div>

      <dl className="mt-4 grid grid-cols-2 gap-x-4 gap-y-3">
        <Field label="Node ID" value={String(node.id)} />
        <Field
          label="Last successful reply"
          value={node.updatedAt > 0 ? formatClock(node.updatedAt) : 'Never'}
        />
        {supervisorState && (
          <Field
            label="Supervisor state"
            value={supervisorLabel(supervisorState)}
          />
        )}
        <div className={cn(supervisorState ? '' : 'col-span-2')}>
          <Field
            label="Configured endpoint"
            value={node.baseUrl}
            title={node.baseUrl}
          />
        </div>
      </dl>
    </>
  )
}

function syncValue(sync: PeerSyncInfo): string {
  switch (sync.state) {
    case 'in_sync':
      return `In sync - match ${sync.matchIndex === null ? '-' : formatCount(sync.matchIndex)}`
    case 'syncing':
      return `Syncing - ${formatCount(sync.lag ?? 0)} missing ${(sync.lag ?? 0) === 1 ? 'entry' : 'entries'}`
    case 'disconnected':
      return 'No status reply - not synchronizing'
    case 'unknown':
      return 'Awaiting replication status'
  }
}

export function NodeInspector({
  node,
  now,
  cluster,
  control,
  onRunAction,
}: {
  node: ClusterNode | null
  now: number | null
  cluster: ClusterView
  control: ControlUiState
  onRunAction: (request: ControlActionRequest) => Promise<ControlActionResult>
}) {
  const [dialogAction, setDialogAction] = useState<'stop' | 'restart' | null>(
    null,
  )
  const [pending, setPending] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)

  if (!node) {
    return null
  }

  const status = node.status
  const connection = resolveConnectionState(node)
  const isLeader = status?.role === 'LEADER'
  const supervisorState = supervisorStateOf(control, node.id)
  const peerSync = derivePeerSync(cluster).get(node.id) ?? null
  const stop = stopAvailability(node, cluster, control)
  const restart = restartAvailability(node, cluster, control)
  const globalBlockedReason =
    !stop.allowed && !restart.allowed
      ? (stop.reason ?? restart.reason)
      : null
  const otherPeers = status
    ? status.peers.filter((peer) => peer.id !== status.nodeId)
    : []
  const peerSyncMap = derivePeerSync(cluster)
  const quorum = quorumSize(cluster.totalCount)
  const isStopped = supervisorState === 'STOPPED' || supervisorState === 'CRASHED'
  const remainingNodes = Math.max(0, cluster.reachableCount - (status ? 1 : 0))

  const openDialog = (action: 'stop' | 'restart') => {
    setActionError(null)
    setDialogAction(action)
  }

  const closeDialog = () => {
    setDialogAction(null)
    setActionError(null)
  }

  const confirmAction = async () => {
    if (!dialogAction) {
      return
    }
    const request: ControlActionRequest =
      dialogAction === 'stop'
        ? { type: 'stop', nodeId: node.id }
        : { type: 'restart', nodeId: node.id }
    setPending(true)
    setActionError(null)
    try {
      const result = await onRunAction(request)
      toast.success(result.message)
      setDialogAction(null)
    } catch (error) {
      const message = controlErrorMessage(error)
      setActionError(message)
      toast.error(message)
    } finally {
      setPending(false)
    }
  }

  const dialogTitle =
    dialogAction === 'stop'
      ? `Stop Node ${node.id}?`
      : isStopped
        ? `Start Node ${node.id}?`
        : `Restart Node ${node.id}?`
  const dialogDescription =
    dialogAction === 'stop' ? (
      <>
        <span className="block">
          This stops Node {node.id}&apos;s managed process through the gateway
          supervisor. The node disconnects from the cluster immediately.
        </span>
        <span className="mt-2 block">
          The remaining {remainingNodes}{' '}
          {remainingNodes === 1 ? 'node keeps' : 'nodes keep'} quorum ({quorum}{' '}
          required). Persistent data in its data directory is preserved.
        </span>
      </>
    ) : isStopped ? (
      <>
        <span className="block">
          This starts a new Node {node.id} process using the existing persistent
          data directory, without deleting any data.
        </span>
        <span className="mt-2 block">
          The node rejoins the cluster and synchronizes any log entries it
          missed while it was down.
        </span>
      </>
    ) : (
      <>
        <span className="block">
          This stops Node {node.id}&apos;s process and starts a new process with
          the same persistent data directory. Existing data is not erased.
        </span>
        <span className="mt-2 block">
          The node briefly disconnects, then rejoins and synchronizes any missing
          log entries. The remaining {remainingNodes}{' '}
          {remainingNodes === 1 ? 'node keeps' : 'nodes keep'} quorum ({quorum}{' '}
          required).
        </span>
      </>
    )

  return (
    <Card
      className={cn(
        'gap-0 border-border/80 bg-card py-0 shadow-none',
        isLeader && 'border-success/40',
      )}
    >
      <CardHeader className="border-b border-border px-5 py-4">
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0">
            <CardTitle className="text-sm font-semibold">
              Node details
            </CardTitle>
            <CardDescription className="mt-1 text-xs">
              Selected from live status replies.
            </CardDescription>
          </div>
          <ConnectionBadge state={connection} />
        </div>
      </CardHeader>

      <CardContent className="p-5">
        {node.isPending ? (
          <InspectorSkeleton nodeId={node.id} />
        ) : status === null ? (
          <DisconnectedDetails
            node={node}
            supervisorState={supervisorState}
          />
        ) : (
          <>
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0">
                <p className="flex items-center gap-1.5 font-mono text-base font-semibold text-foreground">
                  Node {status.nodeId}
                  {isLeader && (
                    <Crown
                      className="size-4 shrink-0 text-success"
                      aria-label="Reports LEADER"
                    />
                  )}
                </p>
                <p className="mt-0.5 font-mono text-[11px] break-all text-muted-foreground">
                  {status.host}:{status.port}
                </p>
              </div>
              <RoleBadge role={status.role} />
            </div>

            <dl className="mt-4 grid grid-cols-2 gap-x-4 gap-y-3">
              <Field
                label="Current term"
                value={formatCount(status.currentTerm)}
              />
              <Field
                label="Leader"
                value={nodeLabel(status.leaderId)}
              />
              <Field
                label="Voted for"
                value={nodeLabel(status.votedFor)}
              />
              <Field
                label="Heartbeat"
                value={heartbeatView(status, now).label}
              />
              <Field
                label="Commit index"
                value={formatCount(status.commitIndex)}
              />
              <Field
                label="Last log index"
                value={formatCount(status.lastLogIndex)}
              />
              <Field
                label="Snapshot index"
                value={formatCount(status.snapshotIndex)}
              />
              <Field
                label="Uncommitted entries"
                value={formatCount(
                  Math.max(0, status.lastLogIndex - status.commitIndex),
                )}
              />
              <Field label="Uptime" value={formatUptime(status.uptimeMs)} />
              <Field
                label="Last successful reply"
                value={
                  node.updatedAt > 0 ? formatClock(node.updatedAt) : 'Never'
                }
              />
              {!isLeader && peerSync && (
                <div className="col-span-2">
                  <Field
                    label="Replication from leader"
                    value={syncValue(peerSync)}
                  />
                </div>
              )}
              {supervisorState && (
                <Field
                  label="Supervisor state"
                  value={supervisorLabel(supervisorState)}
                />
              )}
              <div className="col-span-2">
                <Field
                  label="Configured endpoint"
                  value={node.baseUrl}
                  title={node.baseUrl}
                />
              </div>
            </dl>

            {isLeader && otherPeers.length > 0 && (
              <div className="mt-5 border-t border-border pt-4">
                <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                  Reported peer replication
                </p>
                <ul className="mt-2.5 space-y-2">
                  {otherPeers.map((peer) => {
                    const sync = peerSyncMap.get(peer.id) ?? null
                    return (
                      <li
                        key={peer.id}
                        className="flex items-center justify-between gap-3 rounded-lg border border-border/70 bg-background/40 px-3 py-2"
                      >
                        <div className="min-w-0">
                          <p className="font-mono text-[11px] font-medium text-foreground">
                            Node {peer.id}
                          </p>
                          <p
                            className="truncate font-mono text-[10px] text-muted-foreground"
                            title={peer.address}
                          >
                            {peer.address}
                          </p>
                          {sync && (
                            <p
                              className={cn(
                                'mt-0.5 text-[10px]',
                                sync.state === 'syncing'
                                  ? 'text-warning'
                                  : sync.state === 'disconnected'
                                    ? 'text-danger'
                                    : 'text-muted-foreground',
                              )}
                            >
                              {sync.state === 'disconnected'
                                ? 'No reply - entries will sync on return'
                                : sync.state === 'syncing'
                                  ? `Syncing ${formatCount(sync.lag ?? 0)} missing ${(sync.lag ?? 0) === 1 ? 'entry' : 'entries'}`
                                  : sync.state === 'in_sync'
                                    ? 'In sync'
                                    : 'Replication status pending'}
                            </p>
                          )}
                        </div>
                        <div className="shrink-0 text-right font-mono text-[10px] text-muted-foreground">
                          <p>
                            match{' '}
                            {peer.matchIndex < 0
                              ? '-'
                              : formatCount(peer.matchIndex)}
                          </p>
                          <p>
                            next{' '}
                            {peer.nextIndex < 0
                              ? '-'
                              : formatCount(peer.nextIndex)}
                          </p>
                        </div>
                      </li>
                    )
                  })}
                </ul>
              </div>
            )}
          </>
        )}

        {!node.isPending && status === null && node.error && (
          <div className="mt-4 flex items-start gap-2 text-[11px] leading-relaxed text-muted-foreground">
            <AlertCircle
              className="mt-0.5 size-3.5 shrink-0 text-warning"
              aria-hidden="true"
            />
            <span>
              Polling continues automatically; no simulated state is shown for
              this node.
            </span>
          </div>
        )}

        <div className="mt-5 border-t border-border pt-4">
          <div className="flex items-center justify-between gap-2">
            <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
              Node controls
            </p>
            {supervisorState && (
              <span
                className={cn(
                  'rounded-full border px-2 py-0.5 font-mono text-[10px] font-semibold uppercase tracking-wider',
                  supervisorState === 'RUNNING'
                    ? 'border-success/25 bg-success/10 text-success'
                    : supervisorState === 'STOPPED' ||
                        supervisorState === 'CRASHED'
                      ? 'border-border bg-muted/40 text-muted-foreground'
                      : 'border-warning/25 bg-warning/10 text-warning',
                )}
              >
                {supervisorLabel(supervisorState)}
              </span>
            )}
          </div>

          <div className="mt-3 grid grid-cols-2 gap-2">
            <Button
              type="button"
              variant="destructive"
              size="sm"
              disabled={!stop.allowed}
              title={
                stop.reason ??
                `Stop Node ${node.id} through the gateway supervisor`
              }
              onClick={() => openDialog('stop')}
            >
              <Square className="size-3.5" aria-hidden="true" />
              Stop node
            </Button>
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={!restart.allowed}
              title={
                restart.reason ??
                (isStopped
                  ? `Start Node ${node.id} with its preserved data`
                  : `Restart Node ${node.id} with its preserved data`)
              }
              onClick={() => openDialog('restart')}
            >
              {isStopped ? (
                <Play className="size-3.5" aria-hidden="true" />
              ) : (
                <RotateCcw className="size-3.5" aria-hidden="true" />
              )}
              {isStopped ? 'Start node' : 'Restart node'}
            </Button>
          </div>

          {globalBlockedReason && (
            <p
              role="note"
              className="mt-2 text-[11px] leading-relaxed text-muted-foreground"
            >
              {globalBlockedReason}
            </p>
          )}
          {!globalBlockedReason && stop.allowed === false && restart.allowed && (
            <p className="mt-2 text-[11px] leading-relaxed text-muted-foreground">
              Persistent data in this node&apos;s data directory is kept on
              disk.
            </p>
          )}
          {globalBlockedReason && (
            <p className="mt-2 text-[11px] leading-relaxed text-muted-foreground">
              Stop and restart never delete persistent node data.
            </p>
          )}
        </div>
      </CardContent>

      <ControlConfirmDialog
        open={dialogAction !== null}
        onOpenChange={(open) => {
          if (!open) {
            closeDialog()
          }
        }}
        title={dialogTitle}
        description={dialogDescription}
        confirmLabel={
          dialogAction === 'stop'
            ? 'Stop node'
            : isStopped
              ? 'Start node'
              : 'Restart node'
        }
        pendingLabel={
          dialogAction === 'stop'
            ? 'Stopping node...'
            : isStopped
              ? 'Starting node...'
              : 'Restarting node...'
        }
        pending={pending}
        error={actionError}
        onConfirm={() => {
          void confirmAction()
        }}
        variant={dialogAction === 'stop' ? 'destructive' : 'default'}
        icon={dialogAction === 'stop' ? Square : RotateCcw}
      />
    </Card>
  )
}
