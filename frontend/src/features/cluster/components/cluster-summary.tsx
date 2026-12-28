'use client'

import { motion } from 'framer-motion'
import {
  AlertTriangle,
  Crown,
  Database,
  GitCommitHorizontal,
  Info,
  Server,
  WifiOff,
} from 'lucide-react'
import { Card, CardContent } from '@/components/ui/card'
import { formatCount, termsAgree } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { ClusterView } from '@/types/cluster'

function StatCard({
  label,
  value,
  hint,
  icon: Icon,
  tone = 'default',
  index,
}: {
  label: string
  value: string
  hint: string
  icon: typeof Server
  tone?: 'default' | 'success' | 'warning' | 'danger'
  index: number
}) {
  const iconTone = {
    default: 'border-border bg-muted/40 text-muted-foreground',
    success: 'border-success/25 bg-success/10 text-success',
    warning: 'border-warning/25 bg-warning/10 text-warning',
    danger: 'border-danger/25 bg-danger/10 text-danger',
  }[tone]

  return (
    <motion.div
      initial={{ opacity: 0, y: 4 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.16, delay: index * 0.03, ease: 'easeOut' }}
    >
      <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
        <CardContent className="flex items-start justify-between gap-3 p-4">
          <div className="min-w-0">
            <p className="text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
              {label}
            </p>
            <p className="mt-1.5 font-mono text-xl font-semibold tabular-nums tracking-tight text-foreground">
              {value}
            </p>
            <p className="mt-1 truncate text-[11px] text-muted-foreground">
              {hint}
            </p>
          </div>
          <span
            className={cn(
              'flex size-8 shrink-0 items-center justify-center rounded-lg border',
              iconTone,
            )}
          >
            <Icon className="size-4" aria-hidden="true" />
          </span>
        </CardContent>
      </Card>
    </motion.div>
  )
}

interface Notice {
  key: string
  tone: 'warning' | 'danger' | 'info'
  icon: typeof AlertTriangle
  title: string
  text: string
}

export function ClusterSummary({ cluster }: { cluster: ClusterView }) {
  const statuses = cluster.nodes
    .map((node) => node.status)
    .filter((status): status is NonNullable<typeof status> => status !== null)
  const allPending = cluster.nodes.every((node) => node.isPending)
  const unreachable = cluster.totalCount - cluster.reachableCount

  const notices: Notice[] = []

  if (cluster.hasSplitLeaders) {
    const names = cluster.leaders.map((node) => `Node ${node.id}`).join(', ')
    notices.push({
      key: 'split',
      tone: 'danger',
      icon: AlertTriangle,
      title: 'Multiple leaders reported',
      text: `${names} claim the LEADER role at the same time. This can happen during a partition or election. The dashboard shows the data exactly as reported.`,
    })
  }

  if (!allPending && cluster.reachableCount === 0) {
    notices.push({
      key: 'none',
      tone: 'danger',
      icon: WifiOff,
      title: 'No nodes responded',
      text: 'None of the configured nodes returned a status reply. If this is the hosted demo, the free backend may be waking up (30–60 seconds). Otherwise check that the cluster is running and that the node URLs are correct.',
    })
  } else if (!allPending && cluster.reachableCount > 0 && cluster.leaders.length === 0) {
    const candidates = statuses.filter((status) => status.role === 'CANDIDATE')
    notices.push({
      key: 'no-leader',
      tone: 'warning',
      icon: AlertTriangle,
      title: 'No single leader right now',
      text:
        candidates.length > 0
          ? `${candidates.length} node${candidates.length === 1 ? ' is' : 's are'} CANDIDATE. An election appears to be in progress. Data is shown as each node reports it.`
          : `${cluster.reachableCount} of ${cluster.totalCount} nodes answered, but none reports LEADER. An election may be about to start or no majority is available.`,
    })
  }

  if (!allPending && statuses.length > 1 && !termsAgree(statuses)) {
    const terms = statuses
      .map((status) => `Node ${status.nodeId}: term ${status.currentTerm}`)
      .join(' · ')
    notices.push({
      key: 'terms',
      tone: 'info',
      icon: Info,
      title: 'Nodes report different terms',
      text: `${terms}. A term change may be in progress.`,
    })
  }

  const leaderTone = cluster.hasSplitLeaders ? 'danger' : cluster.leader ? 'success' : 'default'
  const leaderValue = cluster.leader
    ? `Node ${cluster.leader.id}`
    : cluster.hasSplitLeaders
      ? `${cluster.leaders.length} leaders`
      : '—'
  const leaderHint = cluster.leader?.status
    ? `At term ${cluster.leader.status.currentTerm} · voted for ${cluster.leader.status.votedFor === -1 ? 'none' : `node ${cluster.leader.status.votedFor}`}`
    : cluster.hasSplitLeaders
      ? 'Conflicting leader roles reported'
      : 'No single leader reported'

  return (
    <section aria-label="Cluster summary" className="space-y-3">
      <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard
          index={0}
          label="Nodes reachable"
          value={`${cluster.reachableCount} / ${cluster.totalCount}`}
          hint={
            allPending
              ? 'Contacting configured nodes…'
              : unreachable === 0
                ? 'All configured nodes answered'
                : `${unreachable} node${unreachable === 1 ? '' : 's'} did not answer`
          }
          icon={Server}
          tone={
            !allPending && unreachable > 0
              ? cluster.reachableCount === 0
                ? 'danger'
                : 'warning'
              : 'success'
          }
        />
        <StatCard
          index={1}
          label="Leader"
          value={leaderValue}
          hint={leaderHint}
          icon={Crown}
          tone={leaderTone}
        />
        <StatCard
          index={2}
          label="Highest term"
          value={cluster.highestTerm === null ? '—' : formatCount(cluster.highestTerm)}
          hint={
            cluster.highestTerm === null
              ? 'No reachable node yet'
              : 'Across reachable nodes'
          }
          icon={GitCommitHorizontal}
        />
        <StatCard
          index={3}
          label="Highest commit index"
          value={cluster.commitHeight === null ? '—' : formatCount(cluster.commitHeight)}
          hint={
            cluster.commitHeight === null
              ? 'No reachable node yet'
              : 'Across reachable nodes'
          }
          icon={Database}
        />
      </div>

      {notices.length > 0 && (
        <div className="space-y-2" role="status" aria-live="polite">
          {notices.map((notice) => {
            const tone = {
              danger: 'border-danger/25 bg-danger/[0.06] text-danger',
              warning: 'border-warning/25 bg-warning/[0.06] text-warning',
              info: 'border-info/25 bg-info/[0.06] text-info',
            }[notice.tone]
            const Icon = notice.icon
            return (
              <div
                key={notice.key}
                className={cn(
                  'flex items-start gap-3 rounded-xl border px-4 py-3',
                  tone,
                )}
              >
                <Icon className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
                <div className="min-w-0">
                  <p className="text-[13px] font-medium">{notice.title}</p>
                  <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
                    {notice.text}
                  </p>
                </div>
              </div>
            )
          })}
        </div>
      )}
    </section>
  )
}
