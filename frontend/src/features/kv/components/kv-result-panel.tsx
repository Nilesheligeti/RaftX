'use client'

import {
  CircleAlert,
  CircleCheck,
  Info,
  TriangleAlert,
  type LucideIcon,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { formatClock } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { KvOutcome } from '@/lib/api/kv'
import type { KvInterpretation, KvRequestSummary, KvTone } from '../lib/interpret'
import { formatOutcomeBody } from '../lib/interpret'

export interface KvLastResult {
  at: number
  request: KvRequestSummary
  outcome: KvOutcome
  interpretation: KvInterpretation
}

const toneStyles: Record<KvTone, string> = {
  success: 'border-success/30 bg-success/[0.06] text-success',
  warning: 'border-warning/30 bg-warning/[0.06] text-warning',
  danger: 'border-danger/30 bg-danger/[0.06] text-danger',
  info: 'border-info/30 bg-info/[0.06] text-info',
}

const toneIcons: Record<KvTone, LucideIcon> = {
  success: CircleCheck,
  warning: TriangleAlert,
  danger: CircleAlert,
  info: Info,
}

function requestLine(request: KvRequestSummary): string {
  const key = encodeURIComponent(request.key)
  if (request.method === 'GET') {
    return `GET /kv/${key}${request.consistent ? '?consistent=true' : ''}`
  }
  if (request.method === 'PUT') {
    return `PUT /kv/${key}`
  }
  return `DELETE /kv/${key}`
}

export function KvResultPanel({
  result,
  onUseLeader,
}: {
  result: KvLastResult | null
  onUseLeader?: (nodeId: number) => void
}) {
  if (!result) {
    return (
      <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
        <CardHeader className="px-5 pt-5 pb-0">
          <CardTitle className="text-sm font-semibold">Result</CardTitle>
          <CardDescription className="text-xs text-muted-foreground">
            Exact reply from the node for the last request.
          </CardDescription>
        </CardHeader>
        <CardContent className="px-5 pt-4 pb-5">
          <p className="rounded-lg border border-dashed border-border bg-muted/20 px-4 py-5 text-sm text-muted-foreground">
            No request in this session yet. Save, read or delete a key to see
            the node reply here.
          </p>
        </CardContent>
      </Card>
    )
  }

  const { outcome, request, interpretation } = result
  const ToneIcon = toneIcons[interpretation.tone]
  const statusText =
    outcome.status !== null
      ? `HTTP ${outcome.status}`
      : (outcome.transport ?? 'no reply')

  return (
    <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
      <CardHeader className="px-5 pt-5 pb-0">
        <CardTitle className="text-sm font-semibold">Result</CardTitle>
        <CardDescription className="text-xs text-muted-foreground">
          Exact reply from Node {request.nodeId} at {formatClock(result.at)}.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-4 px-5 pt-4 pb-5">
        <div
          className={cn('rounded-lg border px-3 py-3', toneStyles[interpretation.tone])}
          role="status"
          aria-live="polite"
        >
          <div className="flex items-start gap-2">
            <ToneIcon className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
            <div className="min-w-0">
              <p className="text-[13px] font-medium break-words">{interpretation.title}</p>
              <p className="mt-1 text-xs leading-relaxed text-muted-foreground">
                {interpretation.detail}
              </p>
            </div>
          </div>
          {interpretation.mayCommitLater && (
            <p className="mt-2 rounded-md border border-warning/25 bg-warning/[0.06] px-2.5 py-2 text-[11px] leading-relaxed text-warning">
              The entry may still commit. Retrying can duplicate it.
            </p>
          )}
          {interpretation.suggestedLeaderId !== null && onUseLeader && (
            <div className="mt-3">
              <Button
                type="button"
                variant="outline"
                size="xs"
                onClick={() => {
                  if (interpretation.suggestedLeaderId !== null) {
                    onUseLeader(interpretation.suggestedLeaderId)
                  }
                }}
              >
                Select leader Node {interpretation.suggestedLeaderId}
              </Button>
            </div>
          )}
        </div>

        <dl className="grid grid-cols-2 gap-x-3 gap-y-2.5 text-xs">
          <div className="col-span-2 min-w-0">
            <dt className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
              Request
            </dt>
            <dd className="mt-0.5 font-mono break-all text-foreground">
              {requestLine(request)}
            </dd>
          </div>
          <div>
            <dt className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
              Status
            </dt>
            <dd className="mt-0.5 font-mono text-foreground">{statusText}</dd>
          </div>
          <div>
            <dt className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
              Round trip
            </dt>
            <dd className="mt-0.5 font-mono tabular-nums text-foreground">
              {outcome.durationMs} ms
            </dd>
          </div>
        </dl>

        <div>
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Reply body
          </p>
          <pre className="scrollbar-thin mt-1.5 max-h-56 overflow-auto rounded-lg border border-border bg-muted/30 p-3 font-mono text-[11px] leading-relaxed break-words whitespace-pre-wrap text-foreground/90">
            {formatOutcomeBody(outcome)}
          </pre>
        </div>
      </CardContent>
    </Card>
  )
}
