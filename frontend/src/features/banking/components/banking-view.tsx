'use client'

import { useState } from 'react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'
import {
  createAccount,
  deposit,
  getBalance,
  transfer,
  withdraw,
} from '../lib/bank-api'

interface HistoryEntry {
  id: number
  text: string
}

export function BankingView() {
  const { cluster } = useClusterStatus()
  const targetBaseUrl = cluster.leader?.baseUrl ?? null

  const [createAccountId, setCreateAccountId] = useState('1')
  const [createInitial, setCreateInitial] = useState('100')
  const [depositAccountId, setDepositAccountId] = useState('1')
  const [depositAmount, setDepositAmount] = useState('10')
  const [withdrawAccountId, setWithdrawAccountId] = useState('1')
  const [withdrawAmount, setWithdrawAmount] = useState('5')
  const [transferFrom, setTransferFrom] = useState('1')
  const [transferTo, setTransferTo] = useState('2')
  const [transferAmount, setTransferAmount] = useState('5')
  const [balanceAccountId, setBalanceAccountId] = useState('1')
  const [balance, setBalance] = useState<string | null>(null)
  const [history, setHistory] = useState<HistoryEntry[]>([])
  const [message, setMessage] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  if (!targetBaseUrl) {
    return (
      <div role="alert" className="rounded-xl border border-danger/25 bg-danger/[0.06] px-4 py-3 text-sm text-danger">
        No reachable node is available to run bank operations.
      </div>
    )
  }

  const record = (text: string) => {
    setHistory((previous) => [{ id: previous.length + 1, text }, ...previous])
  }

  const runCreate = async () => {
    setError(null)
    setMessage(null)
    try {
      const result = await createAccount(targetBaseUrl, Number(createAccountId), Number(createInitial))
      record(`Create account ${createAccountId} with ${createInitial}`)
      setMessage(`Account ${createAccountId} created (log index ${result.index})`)
    } catch (runError) {
      setError(runError instanceof Error ? runError.message : 'Create failed')
    }
  }

  const runDeposit = async () => {
    setError(null)
    setMessage(null)
    try {
      const result = await deposit(targetBaseUrl, Number(depositAccountId), Number(depositAmount))
      record(`Deposit ${depositAmount} into account ${depositAccountId}`)
      setMessage(`Deposit accepted (log index ${result.index})`)
    } catch (runError) {
      setError(runError instanceof Error ? runError.message : 'Deposit failed')
    }
  }

  const runWithdraw = async () => {
    setError(null)
    setMessage(null)
    try {
      const result = await withdraw(targetBaseUrl, Number(withdrawAccountId), Number(withdrawAmount))
      record(`Withdraw ${withdrawAmount} from account ${withdrawAccountId}`)
      setMessage(`Withdraw accepted (log index ${result.index})`)
    } catch (runError) {
      setError(runError instanceof Error ? runError.message : 'Withdraw failed')
    }
  }

  const runTransfer = async () => {
    setError(null)
    setMessage(null)
    try {
      const result = await transfer(targetBaseUrl, Number(transferFrom), Number(transferTo), Number(transferAmount))
      record(`Transfer ${transferAmount} from ${transferFrom} to ${transferTo}`)
      setMessage(`Transfer accepted (log index ${result.index})`)
    } catch (runError) {
      setError(runError instanceof Error ? runError.message : 'Transfer failed')
    }
  }

  const runBalance = async () => {
    setError(null)
    setMessage(null)
    try {
      const result = await getBalance(targetBaseUrl, Number(balanceAccountId))
      setBalance(String(result.balance))
    } catch (runError) {
      setError(runError instanceof Error ? runError.message : 'Balance check failed')
    }
  }

  return (
    <div className="space-y-7">
      <div className="grid gap-5 md:grid-cols-2">
        <section className="rounded-xl border border-border/80 bg-card p-4">
          <h2 className="text-sm font-semibold">Create account</h2>
          <div className="mt-3 grid gap-2">
            <Input
              aria-label="Account ID"
              value={createAccountId}
              onChange={(event) => setCreateAccountId(event.target.value)}
            />
            <Input
              aria-label="Initial balance"
              type="number"
              value={createInitial}
              onChange={(event) => setCreateInitial(event.target.value)}
            />
          </div>
          <Button type="button" className="mt-3" onClick={() => void runCreate()}>
            Create account
          </Button>
        </section>

        <section className="rounded-xl border border-border/80 bg-card p-4">
          <h2 className="text-sm font-semibold">Deposit</h2>
          <div className="mt-3 grid gap-2">
            <Input
              aria-label="Account ID"
              value={depositAccountId}
              onChange={(event) => setDepositAccountId(event.target.value)}
            />
            <Input
              aria-label="Amount"
              type="number"
              value={depositAmount}
              onChange={(event) => setDepositAmount(event.target.value)}
            />
          </div>
          <Button type="button" className="mt-3" onClick={() => void runDeposit()}>
            Deposit
          </Button>
        </section>

        <section className="rounded-xl border border-border/80 bg-card p-4">
          <h2 className="text-sm font-semibold">Withdraw</h2>
          <div className="mt-3 grid gap-2">
            <Input
              aria-label="Account ID"
              value={withdrawAccountId}
              onChange={(event) => setWithdrawAccountId(event.target.value)}
            />
            <Input
              aria-label="Amount"
              type="number"
              value={withdrawAmount}
              onChange={(event) => setWithdrawAmount(event.target.value)}
            />
          </div>
          <Button type="button" className="mt-3" onClick={() => void runWithdraw()}>
            Withdraw
          </Button>
        </section>

        <section className="rounded-xl border border-border/80 bg-card p-4">
          <h2 className="text-sm font-semibold">Transfer</h2>
          <div className="mt-3 grid gap-2">
            <Input
              aria-label="From account ID"
              value={transferFrom}
              onChange={(event) => setTransferFrom(event.target.value)}
            />
            <Input
              aria-label="To account ID"
              value={transferTo}
              onChange={(event) => setTransferTo(event.target.value)}
            />
            <Input
              aria-label="Amount"
              type="number"
              value={transferAmount}
              onChange={(event) => setTransferAmount(event.target.value)}
            />
          </div>
          <Button type="button" className="mt-3" onClick={() => void runTransfer()}>
            Transfer
          </Button>
        </section>

        <section className="rounded-xl border border-border/80 bg-card p-4">
          <h2 className="text-sm font-semibold">Check balance</h2>
          <div className="mt-3 grid gap-2">
            <Input
              aria-label="Account ID"
              value={balanceAccountId}
              onChange={(event) => setBalanceAccountId(event.target.value)}
            />
          </div>
          <Button type="button" className="mt-3" onClick={() => void runBalance()}>
            Check balance
          </Button>
          {balance !== null && <p className="mt-2 text-sm">Balance: {balance}</p>}
        </section>
      </div>

      {message && <div role="status">{message}</div>}
      {error && <div role="alert">{error}</div>}

      <section className="rounded-xl border border-border/80 bg-card p-4">
        <h2 className="text-sm font-semibold">Transaction history</h2>
        {history.length === 0 ? (
          <p className="mt-2 text-xs text-muted-foreground">No bank operations yet.</p>
        ) : (
          <ul className="mt-2 space-y-1 text-xs">
            {history.map((entry) => (
              <li key={entry.id}>{entry.text}</li>
            ))}
          </ul>
        )}
      </section>
    </div>
  )
}
