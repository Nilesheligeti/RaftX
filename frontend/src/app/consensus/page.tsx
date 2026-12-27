import type { Metadata } from 'next'
import { ConsensusView } from '@/features/consensus/components/consensus-view'

export const metadata: Metadata = { title: 'Consensus' }

export default function ConsensusPage() {
  return <ConsensusView />
}
