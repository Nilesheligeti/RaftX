'use client'

import type { KvMethod } from '@/lib/api/kv'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { formatClock } from '@/lib/format'

export interface KvHistoryEntry {
  id: string
  at: number
  method: KvMethod
  nodeId: number
  key: string
  consistent: boolean
  status: number | null
  durationMs: number
  ok: boolean
  summary: string
}

function methodLabel(entry: KvHistoryEntry): string {
  if (entry.method === 'GET') {
    return entry.consistent ? 'GET consistent' : 'GET local'
  }
  return entry.method
}

export function KvHistory({
  entries,
  onClear,
}: {
  entries: KvHistoryEntry[]
  onClear: () => void
}) {
  return (
    <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
      <CardHeader className="px-5 pt-5 pb-4">
        <div className="flex flex-wrap items-start justify-between gap-2">
          <div>
            <CardTitle className="text-sm font-semibold">Session history</CardTitle>
            <CardDescription className="mt-1 text-xs text-muted-foreground">
              Requests sent from this browser tab only. Kept in memory and
              cleared on reload.
            </CardDescription>
          </div>
          <Button
            type="button"
            variant="outline"
            size="xs"
            onClick={onClear}
            disabled={entries.length === 0}
          >
            Clear history
          </Button>
        </div>
      </CardHeader>
      <CardContent className="px-0 pb-1">
        <div className="overflow-x-auto border-t border-border">
          <Table>
            <TableHeader>
              <TableRow className="border-border hover:bg-transparent">
                <TableHead className="h-9 pl-5 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Time
                </TableHead>
                <TableHead className="h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Node
                </TableHead>
                <TableHead className="h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Request
                </TableHead>
                <TableHead className="h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Key
                </TableHead>
                <TableHead className="h-9 text-right text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Status
                </TableHead>
                <TableHead className="h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Result
                </TableHead>
                <TableHead className="h-9 pr-5 text-right text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Time taken
                </TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {entries.map((entry) => (
                <TableRow key={entry.id} className="border-border">
                  <TableCell className="py-2.5 pl-5 font-mono text-xs whitespace-nowrap text-muted-foreground">
                    {formatClock(entry.at)}
                  </TableCell>
                  <TableCell className="py-2.5 font-mono text-xs whitespace-nowrap">
                    Node {entry.nodeId}
                  </TableCell>
                  <TableCell className="py-2.5 font-mono text-xs whitespace-nowrap">
                    {methodLabel(entry)}
                  </TableCell>
                  <TableCell
                    className="max-w-[160px] truncate py-2.5 font-mono text-xs"
                    title={entry.key}
                  >
                    {entry.key}
                  </TableCell>
                  <TableCell
                    className={
                      entry.ok
                        ? 'py-2.5 text-right font-mono text-xs tabular-nums text-success'
                        : 'py-2.5 text-right font-mono text-xs tabular-nums text-muted-foreground'
                    }
                  >
                    {entry.status === null ? '—' : entry.status}
                  </TableCell>
                  <TableCell
                    className="max-w-[240px] truncate py-2.5 text-xs text-muted-foreground"
                    title={entry.summary}
                  >
                    {entry.summary}
                  </TableCell>
                  <TableCell className="py-2.5 pr-5 text-right font-mono text-xs tabular-nums text-muted-foreground">
                    {entry.durationMs} ms
                  </TableCell>
                </TableRow>
              ))}
              {entries.length === 0 && (
                <TableRow className="border-border hover:bg-transparent">
                  <TableCell
                    colSpan={7}
                    className="py-6 text-center text-sm text-muted-foreground"
                  >
                    No requests in this session yet.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>
  )
}
