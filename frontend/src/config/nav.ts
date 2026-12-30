import type { LucideIcon } from 'lucide-react'
import {
  Activity,
  BarChart3,
  Database,
  GitBranch,
  Landmark,
  LayoutDashboard,
  Network,
  Server,
} from 'lucide-react'

export interface NavItem {
  href: string
  label: string
  description: string
  icon: LucideIcon
}

export const NAV_ITEMS: NavItem[] = [
  {
    href: '/',
    label: 'Cluster',
    description: 'Overview, health and replication',
    icon: LayoutDashboard,
  },
  {
    href: '/visualization',
    label: 'Visualization',
    description: 'Interactive live cluster map',
    icon: Network,
  },
  {
    href: '/nodes',
    label: 'Nodes',
    description: 'Read-only node state',
    icon: Server,
  },
  {
    href: '/kv',
    label: 'Key-Value',
    description: 'Read, write and delete keys',
    icon: Database,
  },
  {
    href: '/consensus',
    label: 'Consensus',
    description: 'Roles, terms and topology',
    icon: GitBranch,
  },
  {
    href: '/benchmark',
    label: 'Benchmarks',
    description: 'Latency, throughput and replication metrics',
    icon: BarChart3,
  },
  {
    href: '/banking',
    label: 'Banking',
    description: 'Account workload simulator',
    icon: Landmark,
  },
  {
    href: '/workloads',
    label: 'Workloads',
    description: 'Banking, inventory, cache and session simulator',
    icon: Activity,
  },
]

export const PAGE_TITLES: Record<string, string> = {
  '/': 'Cluster',
  '/visualization': 'Visualization',
  '/nodes': 'Nodes',
  '/kv': 'Key-Value',
  '/consensus': 'Consensus',
  '/benchmark': 'Benchmarks',
  '/banking': 'Banking',
}
