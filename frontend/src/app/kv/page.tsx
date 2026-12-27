import type { Metadata } from 'next'
import { KvExplorer } from '@/features/kv/components/kv-explorer'

export const metadata: Metadata = { title: 'Key-Value' }

export default function KvPage() {
  return <KvExplorer />
}
