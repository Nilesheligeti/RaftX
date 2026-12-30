export interface BankOperationResult {
  index: number
  term: number
}

export interface BankBalance {
  accountId: number
  balance: number
}

async function request<T>(
  baseUrl: string,
  path: string,
  init?: RequestInit,
): Promise<T> {
  const response = await fetch(baseUrl + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    ...init,
  })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    throw new Error(body?.error ?? `Request failed (${response.status})`)
  }
  return response.json() as Promise<T>
}

export async function createAccount(
  baseUrl: string,
  accountId: number,
  initialBalance: number,
): Promise<BankOperationResult> {
  return request<BankOperationResult>(baseUrl, '/bank/create-account', {
    method: 'POST',
    body: JSON.stringify({ accountId, initialBalance }),
  })
}

export async function deposit(
  baseUrl: string,
  accountId: number,
  amount: number,
): Promise<BankOperationResult> {
  return request<BankOperationResult>(baseUrl, '/bank/deposit', {
    method: 'POST',
    body: JSON.stringify({ accountId, amount }),
  })
}

export async function withdraw(
  baseUrl: string,
  accountId: number,
  amount: number,
): Promise<BankOperationResult> {
  return request<BankOperationResult>(baseUrl, '/bank/withdraw', {
    method: 'POST',
    body: JSON.stringify({ accountId, amount }),
  })
}

export async function transfer(
  baseUrl: string,
  fromAccountId: number,
  toAccountId: number,
  amount: number,
): Promise<BankOperationResult> {
  return request<BankOperationResult>(baseUrl, '/bank/transfer', {
    method: 'POST',
    body: JSON.stringify({ fromAccountId, toAccountId, amount }),
  })
}

export async function getBalance(baseUrl: string, accountId: number): Promise<BankBalance> {
  const response = await fetch(`${baseUrl}/bank/balance?accountId=${accountId}`)
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    throw new Error(body?.error ?? `Request failed (${response.status})`)
  }
  return response.json()
}
