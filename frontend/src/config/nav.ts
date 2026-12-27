import type { LucideIcon } from 'lucide-react'
import { Database, GitBranch, LayoutDashboard, Server } from 'lucide-react'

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
]

export const PAGE_TITLES: Record<string, string> = {
  '/': 'Cluster',
  '/nodes': 'Nodes',
  '/kv': 'Key-Value',
  '/consensus': 'Consensus',
}
