'use client'

import { useRef, useState } from 'react'
import { toast } from 'sonner'
import {
  Eye,
  Info,
  Loader2,
  RotateCcw,
  Save,
  ShieldCheck,
  Trash2,
} from 'lucide-react'
import { PageHeader } from '@/components/layout/page-header'
import { RoleBadge, UnreachableBadge } from '@/components/shared/role-badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'
import { NODE_CONFIGS } from '@/config/env'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'
import type { KvMethod } from '@/lib/api/kv'
import {
  kvFormSchema,
  MAX_KEY_LENGTH,
  MAX_VALUE_LENGTH,
  type KvFormValues,
} from '@/schemas/kv'
import { useKvRequest, type KvOperation } from '../hooks/use-kv-request'
import {
  interpretOutcome,
  type KvInterpretation,
  type KvRequestSummary,
} from '../lib/interpret'
import { DeleteKeyDialog } from './delete-key-dialog'
import { KvHistory, type KvHistoryEntry } from './kv-history'
import { KvResultPanel, type KvLastResult } from './kv-result-panel'

const DEFAULT_NODE_ID = NODE_CONFIGS[0]?.id ?? 1

const TOAST_BY_TONE = {
  success: toast.success,
  warning: toast.warning,
  info: toast.info,
  danger: toast.error,
}

function notifyOutcome(interpretation: KvInterpretation) {
  TOAST_BY_TONE[interpretation.tone](interpretation.title, {
    description: interpretation.detail,
  })
}

export function KvExplorer() {
  const { cluster } = useClusterStatus()
  const mutation = useKvRequest()

  const [nodeId, setNodeId] = useState<number>(DEFAULT_NODE_ID)
  const [key, setKey] = useState('')
  const [value, setValue] = useState('')
  const [keyError, setKeyError] = useState<string | null>(null)
  const [lastResult, setLastResult] = useState<KvLastResult | null>(null)
  const [history, setHistory] = useState<KvHistoryEntry[]>([])
  const [pendingDeleteKey, setPendingDeleteKey] = useState<string | null>(null)
  const historyId = useRef(0)

  const pending = mutation.isPending
  const activeOperation = pending ? mutation.variables : undefined
  const activeMethod = activeOperation?.method ?? null
  const activeConsistent =
    activeMethod === 'GET' && activeOperation?.consistent === true

  const selectedNode =
    cluster.nodes.find((node) => node.id === nodeId) ??
    cluster.nodes[0] ??
    null
  const leader = cluster.leader

  function validate(keyOverride?: string): KvFormValues | null {
    const parsed = kvFormSchema.safeParse({
      key: keyOverride ?? key,
      value,
      nodeId: selectedNode?.id ?? nodeId,
      consistent: false,
    })
    if (!parsed.success) {
      const keyIssue = parsed.error.issues.find((issue) => issue.path[0] === 'key')
      setKeyError(keyIssue?.message ?? 'Check the form values.')
      return null
    }
    setKeyError(null)
    return parsed.data
  }

  function execute(method: KvMethod, consistent = false, keyOverride?: string) {
    if (mutation.isPending) {
      return
    }
    const values = validate(keyOverride)
    if (!values) {
      return
    }
    const config = NODE_CONFIGS.find((node) => node.id === values.nodeId)
    if (!config) {
      toast.error('The selected node is not configured.')
      return
    }
    const request: KvRequestSummary = {
      method,
      key: values.key,
      nodeId: config.id,
      consistent: method === 'GET' && consistent,
    }
    const operation: KvOperation = {
      method,
      baseUrl: config.baseUrl,
      key: values.key,
      value: values.value,
      consistent: request.consistent,
    }
    mutation.mutate(operation, {
      onSuccess: (outcome) => {
        const interpretation = interpretOutcome(request, outcome)
        const at = Date.now()
        historyId.current += 1
        const entry: KvHistoryEntry = {
          id: `${at}-${historyId.current}`,
          at,
          method,
          nodeId: config.id,
          key: values.key,
          consistent: request.consistent,
          status: outcome.status,
          durationMs: outcome.durationMs,
          ok: outcome.ok,
          summary: interpretation.title,
        }
        setHistory((previous) => [entry, ...previous].slice(0, 50))
        setLastResult({ at, request, outcome, interpretation })
        notifyOutcome(interpretation)
      },
    })
  }

  function askDelete() {
    if (mutation.isPending) {
      return
    }
    const values = validate()
    if (!values) {
      return
    }
    setPendingDeleteKey(values.key)
  }

  function confirmDelete() {
    const deleteKeyName = pendingDeleteKey
    setPendingDeleteKey(null)
    if (deleteKeyName !== null) {
      execute('DELETE', false, deleteKeyName)
    }
  }

  function clearForm() {
    setKey('')
    setValue('')
    setKeyError(null)
  }

  const showUseLeader = leader !== null && leader.id !== selectedNode?.id
  const noSingleLeader =
    selectedNode?.status != null &&
    selectedNode.status.role !== 'LEADER' &&
    leader === null &&
    cluster.reachableCount > 0

  return (
    <div className="space-y-7">
      <PageHeader
        eyebrow="Data"
        title="Key-Value Explorer"
        description="Read, write and delete string keys through the real /kv endpoints on a selected node. The backend has no list or scan API, so keys are entered by hand."
      />

      <div className="flex items-start gap-3 rounded-xl border border-border/80 bg-muted/20 px-4 py-3">
        <Info
          className="mt-0.5 size-4 shrink-0 text-muted-foreground"
          aria-hidden="true"
        />
        <div className="min-w-0">
          <p className="text-[13px] font-medium text-foreground">Public demo data</p>
          <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
            Anyone with the link can read, write and delete keys, within the
            rate limit. Do not store personal or sensitive data. A free backend
            may sleep and reset its ephemeral disk.
          </p>
        </div>
      </div>

      <div className="grid gap-5 lg:grid-cols-5">
        <Card className="gap-0 border-border/80 bg-card py-0 shadow-none lg:col-span-3">
          <CardHeader className="px-5 pt-5 pb-0">
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0">
                <CardTitle className="text-sm font-semibold">Request</CardTitle>
                <CardDescription className="mt-1 text-xs text-muted-foreground">
                  Writes and consistent reads on a follower are forwarded by
                  the backend to the current leader.
                </CardDescription>
              </div>
              <Button
                type="button"
                variant="ghost"
                size="xs"
                className="shrink-0 text-muted-foreground"
                disabled={pending || (key.length === 0 && value.length === 0)}
                onClick={clearForm}
              >
                <RotateCcw className="size-3" aria-hidden="true" />
                Clear form
              </Button>
            </div>
          </CardHeader>
          <CardContent className="px-5 pt-5 pb-5">
            <form
              className="space-y-5"
              onSubmit={(event) => {
                event.preventDefault()
                execute('PUT')
              }}
            >
              <div className="space-y-1.5">
                <Label htmlFor="kv-node">Node</Label>
                <Select
                  value={String(selectedNode?.id ?? nodeId)}
                  onValueChange={(next) => {
                    const parsed = Number(next)
                    if (Number.isInteger(parsed) && parsed > 0) {
                      setNodeId(parsed)
                    }
                  }}
                  disabled={pending}
                >
                  <SelectTrigger id="kv-node" className="w-full">
                    <SelectValue placeholder="Select a node" />
                  </SelectTrigger>
                  <SelectContent>
                    {cluster.nodes.map((node) => (
                      <SelectItem key={node.id} value={String(node.id)}>
                        <span className="font-mono">Node {node.id}</span>
                        <span className="text-muted-foreground">·</span>
                        <span>
                          {node.status
                            ? node.status.role
                            : node.isPending
                              ? 'contacting…'
                              : 'unreachable'}
                        </span>
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>

                {selectedNode && (
                  <div className="mt-2 rounded-lg border border-border bg-muted/25 px-3 py-2.5">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <span className="font-mono text-[11px] break-all text-muted-foreground">
                        {selectedNode.baseUrl}
                      </span>
                      {selectedNode.status ? (
                        <RoleBadge role={selectedNode.status.role} />
                      ) : selectedNode.isPending ? (
                        <span className="text-[11px] text-muted-foreground">
                          Contacting…
                        </span>
                      ) : (
                        <UnreachableBadge />
                      )}
                    </div>
                    {selectedNode.error && (
                      <p className="mt-1.5 text-[11px] leading-snug text-warning">
                        Last status check failed: {selectedNode.error}
                      </p>
                    )}
                    {showUseLeader && leader && (
                      <div className="mt-2 flex flex-wrap items-center gap-2">
                        <p className="text-[11px] leading-relaxed text-muted-foreground">
                          Node {leader.id} is the reported leader. Writes and
                          consistent reads are forwarded there.
                        </p>
                        <Button
                          type="button"
                          variant="outline"
                          size="xs"
                          onClick={() => setNodeId(leader.id)}
                          disabled={pending}
                        >
                          Use leader Node {leader.id}
                        </Button>
                      </div>
                    )}
                    {noSingleLeader && (
                      <p className="mt-2 text-[11px] leading-relaxed text-warning">
                        No single leader is reported right now. Writes and
                        consistent reads may return 503 until a leader is
                        elected.
                      </p>
                    )}
                  </div>
                )}
              </div>

              <div className="space-y-1.5">
                <Label htmlFor="kv-key">Key</Label>
                <Input
                  id="kv-key"
                  value={key}
                  onChange={(event) => {
                    setKey(event.target.value)
                    if (keyError) {
                      setKeyError(null)
                    }
                  }}
                  placeholder="for example name"
                  autoComplete="off"
                  spellCheck={false}
                  maxLength={MAX_KEY_LENGTH}
                  className="font-mono"
                  disabled={pending}
                  aria-invalid={keyError !== null}
                  aria-describedby={keyError ? 'kv-key-error' : 'kv-key-help'}
                />
                {keyError ? (
                  <p id="kv-key-error" className="text-xs text-destructive">
                    {keyError}
                  </p>
                ) : (
                  <p id="kv-key-help" className="text-[11px] text-muted-foreground">
                    Sent URL-encoded in the path /kv/{'{key}'}. Keys cannot be
                    blank, contain &quot;/&quot;, or exceed {MAX_KEY_LENGTH}{' '}
                    characters.
                  </p>
                )}
              </div>

              <div className="space-y-1.5">
                <Label htmlFor="kv-value">Value</Label>
                <textarea
                  id="kv-value"
                  value={value}
                  onChange={(event) => setValue(event.target.value)}
                  rows={4}
                  maxLength={MAX_VALUE_LENGTH}
                  placeholder="Value stored as a JSON string. An empty string is allowed."
                  spellCheck={false}
                  disabled={pending}
                  aria-describedby="kv-value-help"
                  className="scrollbar-thin w-full min-w-0 rounded-md border border-input bg-transparent px-3 py-2 font-mono text-sm shadow-xs transition-[color,box-shadow] outline-none placeholder:font-sans placeholder:text-muted-foreground focus-visible:border-ring focus-visible:ring-[3px] focus-visible:ring-ring/50 disabled:cursor-not-allowed disabled:opacity-50 dark:bg-input/30"
                />
                <p id="kv-value-help" className="text-[11px] text-muted-foreground">
                  The backend stores string values only, up to{' '}
                  {MAX_VALUE_LENGTH} characters. Value is used by Save (PUT) and
                  ignored by reads and delete.
                </p>
              </div>

              <div className="flex flex-wrap gap-2">
                <Button type="submit" disabled={pending} className="min-w-[150px]">
                  {activeMethod === 'PUT' ? (
                    <Loader2 className="size-4 animate-spin" aria-hidden="true" />
                  ) : (
                    <Save className="size-4" aria-hidden="true" />
                  )}
                  {activeMethod === 'PUT' ? 'Saving…' : 'Save value (PUT)'}
                </Button>
                <Button
                  type="button"
                  variant="outline"
                  disabled={pending}
                  onClick={() => execute('GET', false)}
                >
                  {activeMethod === 'GET' && !activeConsistent ? (
                    <Loader2 className="size-4 animate-spin" aria-hidden="true" />
                  ) : (
                    <Eye className="size-4" aria-hidden="true" />
                  )}
                  Read local
                </Button>
                <Button
                  type="button"
                  variant="outline"
                  disabled={pending}
                  onClick={() => execute('GET', true)}
                >
                  {activeConsistent ? (
                    <Loader2 className="size-4 animate-spin" aria-hidden="true" />
                  ) : (
                    <ShieldCheck className="size-4" aria-hidden="true" />
                  )}
                  Read consistent
                </Button>
                <Button
                  type="button"
                  variant="destructive"
                  disabled={pending}
                  onClick={askDelete}
                >
                  <Trash2 className="size-4" aria-hidden="true" />
                  Delete key
                </Button>
              </div>

              <p className="text-[11px] leading-relaxed text-muted-foreground">
                Local read returns this node&apos;s state at once and can be
                stale on a follower. Consistent read runs a ReadIndex round
                through the leader and can return 503 when no majority confirms
                leadership. Requests never retry automatically.
              </p>
            </form>
          </CardContent>
        </Card>

        <div className="lg:col-span-2">
          <KvResultPanel result={lastResult} onUseLeader={setNodeId} />
        </div>
      </div>

      <KvHistory entries={history} onClear={() => setHistory([])} />

      <DeleteKeyDialog
        pendingKey={pendingDeleteKey}
        nodeId={selectedNode?.id ?? nodeId}
        pending={pending}
        onCancel={() => setPendingDeleteKey(null)}
        onConfirm={confirmDelete}
      />
    </div>
  )
}
