export type ApiRequest = (path: string, init?: RequestInit) => Promise<Response>

export async function json<T>(request: ApiRequest, path: string, init?: RequestInit): Promise<T> {
  const response = await request(path, init)
  return response.status === 204 ? undefined as T : await response.json() as T
}

export function payload(method: string, value: object): RequestInit {
  return { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(value) }
}

export function upload(file: File) {
  const body = new FormData()
  body.append('file', file)
  return { method: 'POST', body }
}

export function errorText(error: unknown) {
  return error instanceof Error ? error.message : '操作失败，请稍后重试'
}

export function requestId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('')
}
