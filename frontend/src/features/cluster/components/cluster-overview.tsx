'use client'

import { PageHeader } from '@/components/layout/page-header'
import { LastUpdateChip } from '@/components/shared/last-update'
import { ClusterSummary } from './cluster-summary'
import { LeaderPeerTable } from './leader-peer-table'
import { NodeCard } from './node-card'
import { NodeSkeleton } from './node-skeleton'
import { useClusterStatus } from '../hooks/use-cluster-status'

export function ClusterOverview() {
  const { cluster, now } = useClusterStatus()

  return (
    <div className="space-y-7">
      <PageHeader
        eyebrow="Operations"
        title="Cluster overview"
        description="Live state of the configured Raft nodes, polled every second from each node's /status endpoint."
        actions={
          <LastUpdateChip
            lastUpdatedAt={cluster.lastUpdatedAt}
            pending={cluster.nodes.some((node) => node.isPending)}
          />
        }
      />

      <div className="rounded-xl border border-border/80 bg-muted/20 px-4 py-3 text-xs leading-relaxed text-muted-foreground">
        <span className="font-medium text-foreground">How this demo works:</span>{' '}
        three Spring Boot nodes run the real Raft algorithm and exchange
        RequestVote, AppendEntries and InstallSnapshot RPCs. This page shows
        only live replies from their public{' '}
        <code className="font-mono text-foreground/80">/status</code>{' '}
        endpoints, polled every second. No values are simulated.
      </div>

      <ClusterSummary cluster={cluster} />

      <section aria-label="Nodes" className="space-y-3">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <div>
            <h2 className="text-sm font-semibold tracking-tight text-foreground">
              Nodes
            </h2>
            <p className="mt-0.5 text-xs text-muted-foreground">
              Role, heartbeat, term, vote and log positions for each configured
              node.
            </p>
          </div>
          <p className="font-mono text-[11px] text-muted-foreground">
            {cluster.nodes.length} configured
          </p>
        </div>

        <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
          {cluster.nodes.map((node, index) =>
            node.isPending ? (
              <NodeSkeleton key={node.id} />
            ) : (
              <NodeCard key={node.id} node={node} now={now} index={index} />
            ),
          )}
        </div>
      </section>

      <section aria-label="Replication" className="space-y-3">
        <div>
          <h2 className="text-sm font-semibold tracking-tight text-foreground">
            Replication
          </h2>
          <p className="mt-0.5 text-xs text-muted-foreground">
            Leader-side view of peer progress. Rows come from the leader&apos;s
            own peer list.
          </p>
        </div>
        <LeaderPeerTable cluster={cluster} />
      </section>
    </div>
  )
}
