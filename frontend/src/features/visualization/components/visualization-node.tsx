'use client'

import type { ComponentType } from 'react'
import { Handle, Position, type NodeProps, type NodeTypes } from '@xyflow/react'
import {
  Activity,
  Crown,
  Loader2,
  Server,
  WifiOff,
} from 'lucide-react'
import { RoleBadge } from '@/components/shared/role-badge'
import { formatCount } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { Role } from '@/types/api'
import type {
  VisualizationFlowNode,
  VisualizationNodeData,
} from '../lib/build-graph'
import { ConnectionBadge } from './connection-badge'

const roleFrame: Record<Role, string> = {
  LEADER:
    'border-success/65 bg-success/[0.045] ring-4 ring-success/10',
  FOLLOWER:
    'border-info/45 bg-info/[0.025] ring-4 ring-info/[0.06]',
  CANDIDATE:
    'border-warning/60 bg-warning/[0.045] ring-4 ring-warning/10',
}

const disconnectedFrame =
  'border-dashed border-border bg-muted/20'

const roleIconTone: Record<Role, string> = {
  LEADER: 'border-success/25 bg-success/10 text-success',
  FOLLOWER: 'border-info/25 bg-info/10 text-info',
  CANDIDATE: 'border-warning/25 bg-warning/10 text-warning',
}

const heartbeatDot: Record<string, string> = {
  fresh: 'bg-success',
  stale: 'bg-warning',
  lost: 'bg-danger',
  never: 'bg-muted-foreground/50',
  none: 'bg-muted-foreground/40',
}

function RoleIcon({ data }: { data: VisualizationNodeData }) {
  if (data.role === 'LEADER') {
    return <Crown className="size-4" aria-hidden="true" />
  }
  if (data.role === 'CANDIDATE') {
    return <Activity className="size-4" aria-hidden="true" />
  }
  if (data.role === 'FOLLOWER') {
    return <Server className="size-4" aria-hidden="true" />
  }
  if (data.connection === 'connecting') {
    return <Loader2 className="size-4 animate-spin" aria-hidden="true" />
  }
  return <WifiOff className="size-4" aria-hidden="true" />
}

function Metric({
  label,
  value,
}: {
  label: string
  value: string
}) {
  return (
    <div className="rounded-lg border border-border/70 bg-background/45 px-2.5 py-2">
      <p className="text-[9px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
        {label}
      </p>
      <p className="mt-1 font-mono text-[13px] font-semibold tabular-nums text-foreground">
        {value}
      </p>
    </div>
  )
}

export function VisualizationNode({ data }: NodeProps<VisualizationFlowNode>) {
  const frame =
    data.role !== null
      ? roleFrame[data.role]
      : data.connection === 'connecting'
        ? 'border-info/30 bg-info/[0.02] ring-4 ring-info/[0.04]'
        : disconnectedFrame

  const iconTone =
    data.role !== null
      ? roleIconTone[data.role]
      : data.connection === 'connecting'
        ? 'border-info/25 bg-info/10 text-info'
        : 'border-border bg-muted/50 text-muted-foreground'

  return (
    <div
      title={data.isCurrentLeader ? 'Current leader' : undefined}
      className={cn(
        'relative w-[280px] cursor-pointer rounded-2xl border bg-card p-3.5 text-left transition-[border-color,box-shadow] duration-200',
        frame,
        data.isCurrentLeader &&
          'shadow-[0_0_28px_-10px_var(--success)]',
        data.isSelected &&
          'ring-2 ring-primary ring-offset-2 ring-offset-background',
      )}
    >
      <Handle
        type="target"
        position={Position.Top}
        className="!size-2 !border-0 !bg-transparent"
      />

      <div className="flex items-start justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2.5">
          <span
            className={cn(
              'flex size-9 shrink-0 items-center justify-center rounded-xl border',
              iconTone,
            )}
          >
            <RoleIcon data={data} />
          </span>
          <div className="min-w-0">
            <div className="flex items-center gap-1.5">
              <p className="truncate font-mono text-[13px] font-semibold tracking-tight text-foreground">
                Node {data.nodeId}
              </p>
              {(data.isCurrentLeader || data.reportsLeader) && (
                <Crown
                  className="size-3.5 shrink-0 text-success"
                  aria-label={
                    data.isCurrentLeader
                      ? 'Current leader'
                      : 'Reports LEADER'
                  }
                />
              )}
            </div>
            <p
              className="truncate font-mono text-[10px] text-muted-foreground"
              title={data.address}
            >
              {data.address}
            </p>
          </div>
        </div>

        <ConnectionBadge state={data.connection} />
      </div>

      <div className="mt-3 flex items-center justify-between gap-2">
        {data.role ? (
          <RoleBadge role={data.role} />
        ) : (
          <span className="rounded-full border border-border bg-muted/40 px-2 py-0.5 font-mono text-[10px] font-semibold uppercase tracking-wider text-muted-foreground">
            {data.connection === 'connecting'
              ? 'Awaiting status'
              : 'State unavailable'}
          </span>
        )}
        <span className="font-mono text-[11px] text-muted-foreground">
          Term {data.term === null ? '—' : formatCount(data.term)}
        </span>
      </div>

      <div className="mt-3 grid grid-cols-2 gap-2">
        <Metric
          label="Commit index"
          value={
            data.commitIndex === null
              ? '—'
              : formatCount(data.commitIndex)
          }
        />
        <Metric
          label="Last log index"
          value={
            data.lastLogIndex === null
              ? '—'
              : formatCount(data.lastLogIndex)
          }
        />
      </div>

      {data.syncState === 'syncing' &&
        data.syncLag !== null &&
        data.syncLag > 0 && (
          <div className="mt-2.5 flex items-center gap-1.5 rounded-lg border border-warning/30 bg-warning/[0.07] px-2.5 py-1.5 text-[10px] font-medium text-warning">
            <Loader2
              className="size-3 shrink-0 animate-spin"
              aria-hidden="true"
            />
            <span className="truncate">
              Syncing {formatCount(data.syncLag)} missing{' '}
              {data.syncLag === 1 ? 'entry' : 'entries'}
            </span>
          </div>
        )}

      <div className="mt-3 flex items-center gap-1.5 border-t border-border/60 pt-2.5 text-[10px] text-muted-foreground">
        {data.connection === 'connected' ? (
          <span
            className={cn(
              'size-1.5 shrink-0 rounded-full',
              heartbeatDot[data.heartbeatLevel] ?? heartbeatDot.none,
            )}
            aria-hidden="true"
          />
        ) : data.connection === 'connecting' ? (
          <Loader2 className="size-3 shrink-0 animate-spin" aria-hidden="true" />
        ) : (
          <WifiOff className="size-3 shrink-0" aria-hidden="true" />
        )}
        <span
          className="truncate"
          title={
            data.connection === 'disconnected'
              ? (data.error ?? data.heartbeatLabel)
              : data.heartbeatLabel
          }
        >
          {data.heartbeatLabel}
        </span>
      </div>

      <Handle
        type="source"
        position={Position.Bottom}
        className="!size-2 !border-0 !bg-transparent"
      />
    </div>
  )
}

export const visualizationNodeTypes: NodeTypes = {
  raftNode: VisualizationNode as ComponentType<NodeProps>,
}
