import type { Metadata } from 'next'
import { BenchmarkDashboard } from '@/features/benchmark/components/benchmark-dashboard'

export const metadata: Metadata = { title: 'Benchmarks' }

export default function BenchmarkPage() {
  return <BenchmarkDashboard />
}
