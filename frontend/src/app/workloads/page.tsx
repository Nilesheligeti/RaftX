import type { Metadata } from 'next'
import { WorkloadSimulator } from '@/features/workload/components/workload-simulator'

export const metadata: Metadata = { title: 'Workloads' }

export default function WorkloadsPage() {
  return <WorkloadSimulator />
}
