import type { Metadata } from 'next'
import { ClusterVisualizationView } from '@/features/visualization/components/cluster-visualization-view'

export const metadata: Metadata = { title: 'Visualization' }

export default function VisualizationPage() {
  return <ClusterVisualizationView />
}
