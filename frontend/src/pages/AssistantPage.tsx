import { useState } from 'react'
import { Link } from 'react-router'
import { ApiError, api } from '../api/client'
import { ExternalIcon, RefreshIcon } from '../components/icons'
import { Alert, Button, Card, ConfirmDialog, CopyButton, PageHeader, PageLoading, cx } from '../components/ui'
import { formatDateTime } from '../lib/format'
import { useResource } from '../lib/useResource'

type EmbedKind = 'script' | 'iframe'

const EMBED_HELP: Record<EmbedKind, string> = {
  script: 'Adds a chat button to the bottom-right corner of every page it’s on. Paste it just before </body>.',
  iframe: 'Shows the assistant inline, inside the page, wherever you paste it. Adjust width and height to fit your layout.',
}

export function AssistantPage() {
  const assistant = useResource((signal) => api.assistant(signal))
  const documents = useResource((signal) => api.documents(signal))
  const [embedKind, setEmbedKind] = useState<EmbedKind>('script')
  const [confirming, setConfirming] = useState(false)
  const [regenerating, setRegenerating] = useState(false)
  const [regenerateError, setRegenerateError] = useState<string | null>(null)
  const [regenerated, setRegenerated] = useState(false)

  async function regenerate() {
    setRegenerating(true)
    setRegenerateError(null)
    try {
      assistant.setData(await api.regenerateAssistant())
      setConfirming(false)
      setRegenerated(true)
    } catch (e) {
      setRegenerateError(e instanceof ApiError ? e.message : 'Could not regenerate the link. Please try again.')
    } finally {
      setRegenerating(false)
    }
  }

  const readyCount = documents.data?.documents.filter((d) => d.status === 'READY').length

  if (assistant.loading && !assistant.data) return <PageLoading label="Loading your assistant…" />
  if (!assistant.data) {
    return (
      <Alert tone="error" title="Couldn't load your assistant"
        action={<Button variant="secondary" size="sm" onClick={() => assistant.reload()}>Try again</Button>}>
        {assistant.error}
      </Alert>
    )
  }
  const view = assistant.data
  const snippet = embedKind === 'script' ? view.embed.script : view.embed.iframe

  return (
    <>
      <PageHeader title="Assistant" description="Share your assistant with a link, or add it to your website." />

      <div className="space-y-6">
        {regenerated && (
          <Alert tone="success" title="New link created" onDismiss={() => setRegenerated(false)}>
            The old link and embed code no longer work. Update any website that used them with the code below.
          </Alert>
        )}
        {readyCount === 0 && (
          <Alert tone="warning" title="Your knowledge base is empty">
            Your assistant can only answer from your documents, so it can't answer anything yet.{' '}
            <Link to="/dashboard/knowledge-base" className="font-medium underline">Upload a PDF</Link> first.
          </Alert>
        )}

        <Card title="Public link" description="Anyone with this link can ask your assistant questions. No login needed.">
          <div className="flex flex-col gap-2 sm:flex-row">
            <label htmlFor="public-url" className="sr-only">Public assistant link</label>
            <input id="public-url" readOnly value={view.publicUrl} onFocus={(e) => e.target.select()}
              className="min-w-0 flex-1 rounded-lg border-0 bg-slate-50 px-3 py-2 font-mono text-sm text-slate-800 ring-1 ring-inset ring-slate-200 focus:ring-2 focus:ring-indigo-600 focus:outline-none" />
            <div className="flex gap-2">
              <CopyButton text={view.publicUrl} label="Copy link" size="md" />
              <a href={view.publicUrl} target="_blank" rel="noreferrer"
                className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-600 px-3.5 py-2 text-sm font-medium text-white shadow-sm hover:bg-indigo-500 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600">
                Open <ExternalIcon size={16} />
              </a>
            </div>
          </div>
        </Card>

        <Card title="Add to your website" description="Copy one of these snippets into your site’s HTML.">
          <div role="group" aria-label="Embed type" className="inline-flex rounded-lg bg-slate-100 p-1">
            {(['script', 'iframe'] as const).map((kind) => (
              <button key={kind} type="button" aria-pressed={embedKind === kind}
                onClick={() => setEmbedKind(kind)}
                className={cx('rounded-md px-3 py-1.5 text-sm font-medium',
                  embedKind === kind ? 'bg-white text-slate-900 shadow-sm ring-1 ring-slate-200' : 'text-slate-500 hover:text-slate-900')}>
                {kind === 'script' ? 'Chat widget' : 'Inline (iframe)'}
              </button>
            ))}
          </div>
          <p className="mt-3 text-sm text-slate-600">{EMBED_HELP[embedKind]}</p>
          <div className="mt-3 overflow-hidden rounded-lg bg-slate-900">
            <div className="flex items-center justify-between border-b border-slate-700/60 py-1.5 pl-4 pr-1.5">
              <span className="text-xs font-medium text-slate-400">HTML</span>
              <CopyButton text={snippet} label="Copy code" />
            </div>
            <pre className="whitespace-pre-wrap break-all p-4 font-mono text-sm leading-relaxed text-slate-100"><code>{snippet}</code></pre>
          </div>
        </Card>

        <Card title="Regenerate link"
          description="Use this if your link was shared somewhere it shouldn’t be. The current link and embed code stop working immediately.">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <p className="text-sm text-slate-500">
              {view.regeneratedAt ? <>Last regenerated {formatDateTime(view.regeneratedAt)}</> : <>Created {formatDateTime(view.createdAt)}</>}
            </p>
            <Button variant="secondary" icon={<RefreshIcon size={16} />} onClick={() => { setRegenerateError(null); setConfirming(true) }}>
              Regenerate link
            </Button>
          </div>
        </Card>
      </div>

      <ConfirmDialog
        open={confirming}
        title="Regenerate the assistant link?"
        confirmLabel="Regenerate"
        busy={regenerating}
        error={regenerateError}
        onConfirm={regenerate}
        onCancel={() => setConfirming(false)}
      >
        The current link and embed code stop working <strong className="font-semibold text-slate-800">immediately</strong>.
        Visitors using them will see an "invalid link" message until you update your website with the new code.
      </ConfirmDialog>
    </>
  )
}
