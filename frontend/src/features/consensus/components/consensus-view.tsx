'use client'

import { PageHeader } from '@/components/layout/page-header'
import { LastUpdateChip } from '@/components/shared/last-update'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'
import { ProgressPanel } from './progress-panel'
import { TermStrip } from './term-strip'
import { TopologyFlow } from './topology-flow'
import { VoteTable } from './vote-table'

export function ConsensusView() {
  const { cluster, now } = useClusterStatus()

  return (
    <div className="space-y-7">
      <PageHeader
        eyebrow="Consensus"
        title="Raft consensus"
        description="Roles, terms, votes and index progress from each node's /status reply. The browser never calls internal /raft endpoints and cannot start elections or snapshots."
        actions={
          <LastUpdateChip
            lastUpdatedAt={cluster.lastUpdatedAt}
            pending={cluster.nodes.some((node) => node.isPending)}
          />
        }
      />

      <TermStrip cluster={cluster} now={now} />

      <div className="grid gap-5 xl:grid-cols-5">
        <div className="xl:col-span-3">
          <TopologyFlow cluster={cluster} />
        </div>
        <div className="xl:col-span-2">
          <ProgressPanel cluster={cluster} />
        </div>
      </div>

      <VoteTable cluster={cluster} now={now} />

      <p className="text-[11px] leading-relaxed text-muted-foreground">
        There is no log-entry API, so this page cannot list individual log
        entries. It shows only the index positions, roles and votes reported by
        each node.
      </p>
    </div>
  )
}
