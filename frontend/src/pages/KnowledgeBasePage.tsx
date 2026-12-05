import { useCallback, useEffect, useRef, useState, type DragEvent } from 'react'
import { Link } from 'react-router'
import { ApiError, api, uploadDocument } from '../api/client'
import type { DocumentList, DocumentView, Limits } from '../api/types'
import { useAuth } from '../auth/AuthContext'
import { CloseIcon, FileIcon, RefreshIcon, TrashIcon, UploadIcon } from '../components/icons'
import { Alert, Badge, Button, Card, ConfirmDialog, PageHeader, PageLoading, Spinner, cx } from '../components/ui'
import { formatBytes, formatRelative, plural } from '../lib/format'
import { useResource } from '../lib/useResource'

interface UploadItem {
  id: number
  file: File
  phase: 'queued' | 'uploading' | 'processing' | 'failed'
  progress: number
  error?: string
  /** A failure worth trying again (network or server trouble), unlike a file that was rejected. */
  retryable?: boolean
}

type Notice = { tone: 'success' | 'error'; text: string } | null

let nextUploadId = 1

const WELCOME_KEY = 'kda.welcome'

/** Called right after registering, so the knowledge base greets the new organization once. */
export function markNewAccount() {
  try {
    sessionStorage.setItem(WELCOME_KEY, '1')
  } catch {
    // Storage blocked: no welcome banner, nothing else lost.
  }
}

function readWelcome(): boolean {
  try {
    return sessionStorage.getItem(WELCOME_KEY) === '1'
  } catch {
    return false
  }
}

function isPdf(file: File): boolean {
  return file.type === 'application/pdf' || file.name.toLowerCase().endsWith('.pdf')
}

export function KnowledgeBasePage() {
  const { session } = useAuth()
  const [welcome] = useState(readWelcome)
  useEffect(() => {
    try { sessionStorage.removeItem(WELCOME_KEY) } catch { /* ignore */ }
  }, [])
  const docs = useResource((signal) => api.documents(signal))
  const [uploads, setUploads] = useState<UploadItem[]>([])
  const [notice, setNotice] = useState<Notice>(null)
  const [pendingDelete, setPendingDelete] = useState<DocumentView | null>(null)
  const [deleting, setDeleting] = useState(false)
  const [deleteError, setDeleteError] = useState<string | null>(null)
  const queue = useRef<UploadItem[]>([])
  const working = useRef(false)
  const reloadDocs = docs.reload

  const limits = docs.data?.limits
  const documents = docs.data?.documents ?? []
  const inFlight = uploads.filter((u) => u.phase !== 'failed').length
  const slotsLeft = limits ? Math.max(0, limits.maxDocuments - limits.documentCount - inFlight) : 0
  const atLimit = !!limits && limits.documentCount >= limits.maxDocuments

  const update = (id: number, patch: Partial<UploadItem>) =>
    setUploads((items) => items.map((u) => (u.id === id ? { ...u, ...patch } : u)))

  // Uploads run one at a time: each request returns only when the PDF is processed.
  const pump = useCallback(async () => {
    if (working.current) return
    working.current = true
    try {
      for (let next = queue.current.shift(); next; next = queue.current.shift()) {
        update(next.id, { phase: 'uploading', progress: 0 })
        try {
          const doc = await uploadDocument(next.file, (fraction) =>
            update(next.id, fraction >= 1 ? { phase: 'processing', progress: 1 } : { progress: fraction }))
          setUploads((items) => items.filter((u) => u.id !== next.id))
          setNotice(doc.status === 'READY'
            ? { tone: 'success', text: `${doc.filename} is ready: ${plural(doc.pageCount ?? 0, 'page')}, ${plural(doc.chunkCount, 'section')} indexed.` }
            : { tone: 'error', text: `${doc.filename} could not be processed: ${doc.errorMessage ?? 'unknown error'}` })
        } catch (e) {
          // Status 0 is a network failure: the request never got an answer, so it is worth retrying.
          update(next.id, {
            phase: 'failed',
            error: e instanceof ApiError ? e.message : 'Upload failed. Check your connection and try again.',
            retryable: !(e instanceof ApiError) || e.status === 0 || e.status >= 500 || e.status === 408 || e.status === 429,
          })
        }
        await reloadDocs(true)
      }
    } finally {
      working.current = false
    }
  }, [reloadDocs])

  function addFiles(files: File[], currentLimits: Limits) {
    if (files.length === 0) return
    setNotice(null)
    let slots = slotsLeft
    const items: UploadItem[] = files.map((file) => {
      const item: UploadItem = { id: nextUploadId++, file, phase: 'queued', progress: 0 }
      if (!isPdf(file)) return { ...item, phase: 'failed', error: 'Only PDF files can be uploaded.' }
      if (file.size > currentLimits.maxFileSizeBytes) {
        return { ...item, phase: 'failed', error: `This file is ${formatBytes(file.size)}; the maximum is ${formatBytes(currentLimits.maxFileSizeBytes)}.` }
      }
      if (slots <= 0) {
        return { ...item, phase: 'failed', error: `You've reached the limit of ${currentLimits.maxDocuments} documents. Delete one to upload another.` }
      }
      slots -= 1
      return item
    })
    setUploads((existing) => [...existing, ...items])
    queue.current.push(...items.filter((u) => u.phase === 'queued'))
    void pump()
  }

  /** Sends a failed upload again (same file). */
  function retryUpload(item: UploadItem) {
    if (slotsLeft <= 0) return
    setNotice(null)
    const again: UploadItem = { ...item, phase: 'queued', progress: 0, error: undefined, retryable: undefined }
    setUploads((items) => items.map((u) => (u.id === item.id ? again : u)))
    queue.current.push(again)
    void pump()
  }

  /** Processes a FAILED document again from the PDF already stored on the server. */
  const [retrying, setRetrying] = useState<Set<string>>(new Set())
  async function retryDocument(doc: DocumentView) {
    setNotice(null)
    setRetrying((ids) => new Set(ids).add(doc.id))
    try {
      const result = await api.retryDocument(doc.id)
      setNotice(result.status === 'READY'
        ? { tone: 'success', text: `${result.filename} is ready: ${plural(result.pageCount ?? 0, 'page')}, ${plural(result.chunkCount, 'section')} indexed.` }
        : { tone: 'error', text: `${result.filename} still could not be processed: ${result.errorMessage ?? 'unknown error'}` })
    } catch (e) {
      setNotice({ tone: 'error', text: e instanceof ApiError ? e.message : `Could not retry ${doc.filename}. Please try again.` })
    } finally {
      setRetrying((ids) => {
        const next = new Set(ids)
        next.delete(doc.id)
        return next
      })
      await reloadDocs(true)
    }
  }

  // While a document is PROCESSING (e.g. uploaded from another tab), refresh until it settles.
  const processing = documents.some((d) => d.status === 'PROCESSING')
  useEffect(() => {
    if (!processing || inFlight > 0) return
    const timer = window.setInterval(() => void reloadDocs(true), 3000)
    return () => window.clearInterval(timer)
  }, [processing, inFlight, reloadDocs])

  async function confirmDelete() {
    if (!pendingDelete) return
    setDeleting(true)
    setDeleteError(null)
    try {
      await api.deleteDocument(pendingDelete.id)
      // Show the result at once, then confirm it with the server.
      if (docs.data) {
        const remaining = docs.data.documents.filter((d) => d.id !== pendingDelete.id)
        docs.setData({ documents: remaining, limits: { ...docs.data.limits, documentCount: remaining.length } })
      }
      setNotice({ tone: 'success', text: `${pendingDelete.filename} was deleted. Your assistant no longer uses it.` })
      setPendingDelete(null)
      await reloadDocs(true)
    } catch (e) {
      setDeleteError(e instanceof ApiError ? e.message : 'Could not delete the document. Please try again.')
      if (e instanceof ApiError && e.status === 404) await reloadDocs(true)
    } finally {
      setDeleting(false)
    }
  }

  return (
    <>
      <PageHeader
        title="Knowledge base"
        description="The PDFs your assistant answers from. It only uses what's in these documents."
        actions={limits && (
          <Badge tone={atLimit ? 'amber' : 'slate'}>
            {limits.documentCount}/{limits.maxDocuments} documents
          </Badge>
        )}
      />

      <div className="space-y-6">
        {welcome && documents.length === 0 && !docs.loading && (
          <Alert tone="success" title={`Welcome, ${session?.organization.name}!`}>
            Start by uploading the PDFs your assistant should answer from: policies, handbooks, FAQs.
            Then share your assistant from the <Link to="/dashboard/assistant" className="font-medium underline">Assistant</Link> page.
          </Alert>
        )}
        {notice && <Alert tone={notice.tone} onDismiss={() => setNotice(null)}>{notice.text}</Alert>}

        {docs.loading && !docs.data ? (
          <PageLoading label="Loading your documents…" />
        ) : docs.error && !docs.data ? (
          <Alert tone="error" title="Couldn't load your documents" action={<Button variant="secondary" size="sm" onClick={() => docs.reload()}>Try again</Button>}>
            {docs.error}
          </Alert>
        ) : limits && (
          <>
            <UploadZone limits={limits} disabled={atLimit || slotsLeft === 0} atLimit={atLimit}
              onFiles={(files) => addFiles(files, limits)} />

            {uploads.length > 0 && (
              <ul className="space-y-2" aria-label="Uploads">
                {uploads.map((u) => (
                  <UploadRow key={u.id} item={u} canRetry={slotsLeft > 0} onRetry={() => retryUpload(u)}
                    onDismiss={() => setUploads((items) => items.filter((x) => x.id !== u.id))} />
                ))}
              </ul>
            )}

            <DocumentsCard documents={documents} data={docs.data} retrying={retrying} onRetry={(d) => void retryDocument(d)}
              onDelete={(d) => { setDeleteError(null); setPendingDelete(d) }} />
          </>
        )}
      </div>

      <ConfirmDialog
        open={pendingDelete !== null}
        title={`Delete ${pendingDelete?.filename ?? 'document'}?`}
        confirmLabel="Delete document"
        busy={deleting}
        error={deleteError}
        onConfirm={confirmDelete}
        onCancel={() => setPendingDelete(null)}
      >
        Your assistant stops using it immediately, and its file and indexed text are removed. This can't be undone.
      </ConfirmDialog>
    </>
  )
}

function UploadZone({ limits, disabled, atLimit, onFiles }: {
  limits: Limits
  disabled: boolean
  atLimit: boolean
  onFiles: (files: File[]) => void
}) {
  const input = useRef<HTMLInputElement>(null)
  const [dragging, setDragging] = useState(false)

  function onDrop(event: DragEvent) {
    event.preventDefault()
    setDragging(false)
    if (!disabled) onFiles(Array.from(event.dataTransfer.files))
  }

  return (
    <div
      onDragOver={(e) => { e.preventDefault(); if (!disabled) setDragging(true) }}
      onDragLeave={() => setDragging(false)}
      onDrop={onDrop}
      className={cx(
        'rounded-xl border-2 border-dashed px-6 py-10 text-center transition-colors',
        disabled ? 'border-slate-200 bg-slate-50' : dragging ? 'border-indigo-500 bg-indigo-50' : 'border-slate-300 bg-white',
      )}
    >
      <div className={cx('mx-auto flex size-12 items-center justify-center rounded-full', disabled ? 'bg-slate-100 text-slate-400' : 'bg-indigo-50 text-indigo-600')}>
        <UploadIcon size={22} />
      </div>
      {atLimit ? (
        <>
          <p className="mt-4 text-sm font-medium text-slate-900">You've reached the limit of {limits.maxDocuments} documents</p>
          <p className="mt-1 text-sm text-slate-600">Delete a document to upload another.</p>
        </>
      ) : (
        <>
          <p className="mt-4 text-sm font-medium text-slate-900">
            {dragging ? 'Drop to upload' : 'Drag PDFs here, or'}{' '}
            {!dragging && (
              <button type="button" disabled={disabled} onClick={() => input.current?.click()}
                className="font-semibold text-indigo-600 hover:text-indigo-500 focus-visible:outline-2 focus-visible:outline-indigo-600 disabled:text-slate-400">
                choose files
              </button>
            )}
          </p>
          <p className="mt-1 text-sm text-slate-500">
            PDF only · up to {limits.maxPages} pages · {formatBytes(limits.maxFileSizeBytes)} per file
          </p>
        </>
      )}
      <input ref={input} type="file" accept="application/pdf,.pdf" multiple className="sr-only" tabIndex={-1}
        aria-hidden="true"
        onChange={(e) => { onFiles(Array.from(e.target.files ?? [])); e.target.value = '' }} />
    </div>
  )
}

function UploadRow({ item, canRetry, onRetry, onDismiss }: {
  item: UploadItem
  canRetry: boolean
  onRetry: () => void
  onDismiss: () => void
}) {
  const label = item.phase === 'queued' ? 'Waiting…'
    : item.phase === 'uploading' ? `Uploading… ${Math.round(item.progress * 100)}%`
    : item.phase === 'processing' ? 'Processing: reading pages and indexing text…'
    : item.error
  return (
    <li className={cx('flex items-start gap-3 rounded-lg bg-white p-3 ring-1', item.phase === 'failed' ? 'ring-red-200' : 'ring-slate-200')}>
      <div className={cx('mt-0.5', item.phase === 'failed' ? 'text-red-500' : 'text-slate-400')}>
        {item.phase === 'failed' ? <FileIcon /> : <Spinner className="size-[18px] text-indigo-600" />}
      </div>
      <div className="min-w-0 flex-1">
        <p className="truncate text-sm font-medium text-slate-900">{item.file.name}</p>
        <p className={cx('mt-0.5 text-sm', item.phase === 'failed' ? 'text-red-700' : 'text-slate-500')} aria-live="polite">{label}</p>
        {(item.phase === 'uploading' || item.phase === 'processing') && (
          <div className="mt-2 h-1.5 overflow-hidden rounded-full bg-slate-100">
            <div className={cx('h-full rounded-full bg-indigo-600 transition-[width]', item.phase === 'processing' && 'animate-pulse')}
              style={{ width: `${Math.max(4, item.progress * 100)}%` }} />
          </div>
        )}
      </div>
      {item.phase === 'failed' && item.retryable && (
        <Button variant="secondary" size="sm" onClick={onRetry} disabled={!canRetry} icon={<RefreshIcon size={14} />}
          aria-label={`Retry uploading ${item.file.name}`}>
          Retry
        </Button>
      )}
      {item.phase === 'failed' && (
        <button type="button" onClick={onDismiss} className="rounded p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600" aria-label={`Dismiss ${item.file.name}`}>
          <CloseIcon size={16} />
        </button>
      )}
    </li>
  )
}

function StatusBadge({ doc }: { doc: DocumentView }) {
  if (doc.status === 'READY') return <Badge tone="green">Ready</Badge>
  if (doc.status === 'FAILED') return <Badge tone="red">Failed</Badge>
  return <Badge tone="amber" icon={<Spinner className="size-3" />}>Processing</Badge>
}

function DocumentsCard({ documents, data, retrying, onRetry, onDelete }: {
  documents: DocumentView[]
  data: DocumentList | null
  retrying: Set<string>
  onRetry: (doc: DocumentView) => void
  onDelete: (doc: DocumentView) => void
}) {
  if (!data) return null
  const ready = documents.filter((d) => d.status === 'READY').length
  return (
    <Card
      title="Documents"
      description={documents.length === 0 ? undefined : `${plural(ready, 'document')} ready for your assistant.`}
    >
      {documents.length === 0 ? (
        <div className="py-6 text-center">
          <FileIcon size={28} className="mx-auto text-slate-300" />
          <p className="mt-3 text-sm font-medium text-slate-900">No documents yet</p>
          <p className="mt-1 text-sm text-slate-500">Upload your first PDF above. Your assistant can't answer anything until you do.</p>
        </div>
      ) : (
        <ul className="-my-3 divide-y divide-slate-100">
          {documents.map((doc) => (
            <li key={doc.id} className="flex items-start gap-3 py-3">
              <FileIcon className={cx('mt-0.5 shrink-0', doc.status === 'FAILED' ? 'text-red-400' : 'text-slate-400')} />
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
                  <p className="min-w-0 truncate text-sm font-medium text-slate-900" title={doc.filename}>{doc.filename}</p>
                  <StatusBadge doc={doc} />
                </div>
                <p className="mt-0.5 text-sm text-slate-500">
                  {doc.pageCount != null && <>{plural(doc.pageCount, 'page')} · </>}
                  {formatBytes(doc.sizeBytes)} · uploaded <time dateTime={doc.uploadedAt} title={new Date(doc.uploadedAt).toLocaleString()}>{formatRelative(doc.uploadedAt)}</time>
                </p>
                {retrying.has(doc.id) ? (
                  <p className="mt-1 text-sm text-slate-500" aria-live="polite">Retrying: reading pages and indexing text…</p>
                ) : doc.status === 'FAILED' && doc.errorMessage && (
                  <p className="mt-1 text-sm text-red-700">{doc.errorMessage}</p>
                )}
              </div>
              {doc.status === 'FAILED' && (
                <Button variant="secondary" size="sm" onClick={() => onRetry(doc)} loading={retrying.has(doc.id)}
                  aria-label={`Retry processing ${doc.filename}`} icon={<RefreshIcon size={14} />}>
                  Retry
                </Button>
              )}
              <Button variant="ghost" size="sm" onClick={() => onDelete(doc)} disabled={doc.status === 'PROCESSING' || retrying.has(doc.id)}
                aria-label={`Delete ${doc.filename}`} icon={<TrashIcon size={16} />}>
                <span className="hidden sm:inline">Delete</span>
              </Button>
            </li>
          ))}
        </ul>
      )}
    </Card>
  )
}
