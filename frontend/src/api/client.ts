import type {
  Account, AskResponse, ConversationTurn, AssistantView, AuthResponse, DocumentList, DocumentView, PublicAssistantInfo, Usage,
} from './types'

export const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080').replace(/\/+$/, '')

/** Every failed call becomes one of these, with a message that is safe to show as-is. */
export class ApiError extends Error {
  readonly status: number
  readonly code: string

  constructor(status: number, code: string, message: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

const NETWORK_ERROR = new ApiError(0, 'NETWORK_ERROR',
  "Can't reach the server. Check your connection and try again.")

function fallbackMessage(status: number): string {
  if (status === 401) return 'Your session has ended. Please log in again.'
  if (status === 404) return "That item doesn't exist (it may have been deleted)."
  if (status === 413) return 'That file is too large.'
  if (status >= 500) return 'Something went wrong on our side. Please try again in a moment.'
  return 'The request could not be completed.'
}

/** Turns the backend's {"error","message"} body (or anything else) into an ApiError. */
function toApiError(status: number, body: unknown): ApiError {
  if (body && typeof body === 'object' && 'message' in body && typeof body.message === 'string') {
    const code = 'error' in body && typeof body.error === 'string' ? body.error : 'ERROR'
    return new ApiError(status, code, body.message)
  }
  return new ApiError(status, 'ERROR', fallbackMessage(status))
}

function parseJson(text: string): unknown {
  if (!text) return null
  try {
    return JSON.parse(text)
  } catch {
    return null
  }
}

// ----------------------------------------------------------------- session token

let accessToken: string | null = null
let onUnauthorized: (() => void) | null = null

/** Set by the auth context: the token for dashboard calls, and what to do when it's rejected. */
export function configureAuth(token: string | null, handler: (() => void) | null) {
  accessToken = token
  onUnauthorized = handler
}

interface RequestOptions {
  method?: string
  body?: unknown
  auth?: boolean
  signal?: AbortSignal
}

async function request<T>(path: string, { method = 'GET', body, auth = false, signal }: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (auth && accessToken) headers.Authorization = `Bearer ${accessToken}`

  let response: Response
  try {
    response = await fetch(API_BASE_URL + path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal,
    })
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') throw e
    throw NETWORK_ERROR
  }

  const data = parseJson(await response.text())
  if (!response.ok) {
    if (auth && response.status === 401) onUnauthorized?.()
    throw toApiError(response.status, data)
  }
  return data as T
}

// ----------------------------------------------------------------- endpoints

export const api = {
  register: (organizationName: string, email: string, password: string) =>
    request<AuthResponse>('/api/auth/register', { method: 'POST', body: { organizationName, email, password } }),
  login: (email: string, password: string) =>
    request<AuthResponse>('/api/auth/login', { method: 'POST', body: { email, password } }),

  me: (signal?: AbortSignal) => request<Account>('/api/dashboard/me', { auth: true, signal }),

  documents: (signal?: AbortSignal) => request<DocumentList>('/api/dashboard/documents', { auth: true, signal }),
  /** Processes a FAILED document again from its stored PDF; resolves with it READY or FAILED. */
  retryDocument: (id: string) =>
    request<DocumentView>(`/api/dashboard/documents/${encodeURIComponent(id)}/retry`, { method: 'POST', auth: true }),
  deleteDocument: (id: string) =>
    request<void>(`/api/dashboard/documents/${encodeURIComponent(id)}`, { method: 'DELETE', auth: true }),

  assistant: (signal?: AbortSignal) => request<AssistantView>('/api/dashboard/assistant', { auth: true, signal }),
  regenerateAssistant: () =>
    request<AssistantView>('/api/dashboard/assistant/regenerate', { method: 'POST', auth: true }),

  usage: (signal?: AbortSignal) => request<Usage>('/api/dashboard/usage', { auth: true, signal }),

  publicAssistant: (token: string, signal?: AbortSignal) =>
    request<PublicAssistantInfo>(`/api/public/assistants/${encodeURIComponent(token)}`, { signal }),
  ask: (assistantToken: string, question: string, history: ConversationTurn[] = []) =>
    request<AskResponse>('/api/ask', { method: 'POST', body: { assistantToken, question, history } }),
}

/**
 * Uploads a PDF with progress reporting (fetch can't report upload progress, XHR can).
 * Resolves when the backend has finished processing it: the returned document is READY,
 * or FAILED with an errorMessage.
 */
export function uploadDocument(file: File, onProgress: (fraction: number) => void): Promise<DocumentView> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('POST', `${API_BASE_URL}/api/dashboard/documents`)
    if (accessToken) xhr.setRequestHeader('Authorization', `Bearer ${accessToken}`)
    xhr.setRequestHeader('Accept', 'application/json')
    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable) onProgress(event.loaded / event.total)
    }
    xhr.upload.onload = () => onProgress(1)
    xhr.onload = () => {
      const data = parseJson(xhr.responseText)
      if (xhr.status >= 200 && xhr.status < 300) {
        resolve(data as DocumentView)
        return
      }
      if (xhr.status === 401) onUnauthorized?.()
      reject(toApiError(xhr.status, data))
    }
    xhr.onerror = () => reject(NETWORK_ERROR)
    const form = new FormData()
    form.append('file', file)
    xhr.send(form)
  })
}
