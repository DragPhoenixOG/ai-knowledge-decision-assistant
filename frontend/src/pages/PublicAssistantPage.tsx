import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent, type ReactNode } from 'react'
import { useParams } from 'react-router'
import { ApiError, api } from '../api/client'
import type { AnswerSoFar, AskResponse, ConversationTurn, DecisionResult } from '../api/types'
import { AnswerText, SourceList } from '../components/AnswerText'
import { AlertIcon, InfoIcon, Logo, RefreshIcon, ScaleIcon, SendIcon } from '../components/icons'
import { Spinner, cx } from '../components/ui'
import { decisionLabel, decisionValue } from '../lib/decisions'
import { useResource } from '../lib/useResource'

const MAX_QUESTION_LENGTH = 1000
/** Earlier question/answer pairs sent with each question, so follow-ups ("what do they do?") make sense. */
const MAX_HISTORY_TURNS = 3

type Message =
  | { id: number; role: 'visitor'; text: string }
  | { id: number; role: 'writing'; answer: AnswerSoFar }
  | { id: number; role: 'assistant'; response: AskResponse }
  | { id: number; role: 'error'; text: string; question: string }

let nextMessageId = 1

/**
 * The assistant's standalone page: no login, works full-screen or inside an <iframe>.
 * Talks only to the public endpoints, identified by the token in the URL.
 */
export function PublicAssistantPage() {
  const { token = '' } = useParams()
  const info = useResource((signal) => api.publicAssistant(token, signal))

  useEffect(() => {
    if (info.data) document.title = `${info.data.organizationName} assistant`
  }, [info.data])

  if (info.loading && !info.data) {
    return (
      <Shell>
        <div className="flex flex-1 items-center justify-center gap-3 text-sm text-slate-500" role="status">
          <Spinner /> Connecting…
        </div>
      </Shell>
    )
  }
  if (!info.data) {
    const invalid = info.errorCode === 'INVALID_ASSISTANT_TOKEN'
    return (
      <Shell>
        <div className="flex flex-1 flex-col items-center justify-center px-6 text-center">
          <div className="flex size-12 items-center justify-center rounded-full bg-slate-100 text-slate-500"><InfoIcon size={22} /></div>
          <h1 className="mt-4 text-base font-semibold text-slate-900">
            {invalid ? 'This assistant link isn’t valid' : 'Can’t reach the assistant'}
          </h1>
          <p className="mt-2 max-w-sm text-sm text-slate-600">
            {invalid
              ? 'It may have been replaced with a new link. Please ask the website owner for the current one.'
              : info.error}
          </p>
          {!invalid && (
            <button type="button" onClick={() => info.reload()} className="mt-4 text-sm font-medium text-indigo-600 hover:text-indigo-500">Try again</button>
          )}
        </div>
      </Shell>
    )
  }
  return <Chat token={token} organizationName={info.data.organizationName} />
}

function Shell({ children, organizationName, action }: { children: ReactNode; organizationName?: string; action?: ReactNode }) {
  return (
    <div className="flex h-dvh flex-col bg-white">
      <header className="flex shrink-0 items-center gap-3 border-b border-slate-200 px-4 py-3">
        <Logo size={30} />
        <div className="min-w-0 flex-1">
          <p className="truncate text-sm font-semibold text-slate-900">{organizationName ? `${organizationName} assistant` : 'Assistant'}</p>
          <p className="text-xs text-slate-500">Answers come from {organizationName ? `${organizationName}'s` : 'the organization’s'} documents</p>
        </div>
        {action}
      </header>
      {children}
    </div>
  )
}

function Chat({ token, organizationName }: { token: string; organizationName: string }) {
  const [messages, setMessages] = useState<Message[]>([])
  const [draft, setDraft] = useState('')
  const [pending, setPending] = useState(false)
  const listEnd = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLTextAreaElement>(null)

  useEffect(() => {
    listEnd.current?.scrollIntoView({ behavior: 'smooth', block: 'end' })
  }, [messages, pending])

  // Grow the textarea with its content, up to about six lines.
  useEffect(() => {
    const el = input.current
    if (!el) return
    el.style.height = 'auto'
    el.style.height = `${Math.min(el.scrollHeight, 144)}px`
  }, [draft])

  async function ask(question: string) {
    const text = question.trim()
    if (!text || pending) return
    const history = historyFrom(messages)
    setMessages((m) => [...m, { id: nextMessageId++, role: 'visitor', text }])
    setDraft('')
    setPending(true)
    // The answer appears while it is being written, then the finished one takes its place.
    const answerId = nextMessageId++
    const show = (message: Message) => setMessages((m) =>
      m.some((x) => x.id === answerId) ? m.map((x) => (x.id === answerId ? message : x)) : [...m, message])
    try {
      const response = await api.askStream(token, text, history,
        (answer) => show({ id: answerId, role: 'writing', answer }))
      show({ id: answerId, role: 'assistant', response })
    } catch (e) {
      const message = e instanceof ApiError ? e.message : 'Something went wrong. Please try again.'
      show({ id: answerId, role: 'error', text: message, question: text })
    } finally {
      setPending(false)
      input.current?.focus()
    }
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    void ask(draft)
  }

  function onKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault()
      void ask(draft)
    }
  }

  function newChat() {
    setMessages([])
    setDraft('')
    input.current?.focus()
  }

  const tooLong = draft.length > MAX_QUESTION_LENGTH
  const newChatButton = messages.length > 0 && (
    <button type="button" onClick={newChat} disabled={pending} title="Start a new conversation"
      className="flex shrink-0 items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-xs font-medium text-slate-600 ring-1 ring-slate-200 hover:bg-slate-50 hover:text-slate-900 disabled:opacity-50">
      <RefreshIcon size={14} /> New chat
    </button>
  )

  return (
    <Shell organizationName={organizationName} action={newChatButton}>
      <div className="flex-1 overflow-y-auto">
        <div className="mx-auto max-w-2xl space-y-4 px-4 py-6" aria-live="polite" aria-busy={pending}>
          <AssistantBubble>
            <p>Hi! Ask me anything about {organizationName}. I answer only from {organizationName}'s documents and show you the pages I used.</p>
          </AssistantBubble>

          {messages.map((message) => {
            if (message.role === 'visitor') {
              return (
                <div key={message.id} className="flex justify-end">
                  <p className="max-w-[85%] whitespace-pre-wrap rounded-2xl rounded-br-md bg-indigo-600 px-4 py-2.5 text-sm text-white">{message.text}</p>
                </div>
              )
            }
            if (message.role === 'error') {
              return (
                <div key={message.id} className="flex max-w-[85%] gap-3 rounded-2xl rounded-bl-md bg-red-50 px-4 py-3 text-sm text-red-800 ring-1 ring-red-100" role="alert">
                  <AlertIcon className="mt-0.5 shrink-0" />
                  <div>
                    <p>{message.text}</p>
                    <button type="button" onClick={() => void ask(message.question)} disabled={pending}
                      className="mt-1 font-medium underline hover:no-underline disabled:opacity-50">Try again</button>
                  </div>
                </div>
              )
            }
            if (message.role === 'writing') {
              return (
                <AssistantBubble key={message.id}>
                  <AnswerText text={message.answer.text} references={message.answer.references} streaming />
                  <SourceList references={message.answer.references} />
                </AssistantBubble>
              )
            }
            return <Answer key={message.id} response={message.response} />
          })}

          {pending && !messages.some((m) => m.role === 'writing') && <Preparing />}
          <div ref={listEnd} />
        </div>
      </div>

      <form onSubmit={onSubmit} className="shrink-0 border-t border-slate-200 bg-white px-4 py-3">
        <div className="mx-auto max-w-2xl">
          <div className={cx('flex items-end gap-2 rounded-xl px-3 py-2 ring-1 focus-within:ring-2',
            tooLong ? 'ring-red-400 focus-within:ring-red-500' : 'ring-slate-300 focus-within:ring-indigo-600')}>
            <label htmlFor="question" className="sr-only">Your question</label>
            <textarea id="question" ref={input} rows={1} value={draft} autoFocus
              onChange={(e) => setDraft(e.target.value)} onKeyDown={onKeyDown}
              placeholder="Ask a question…"
              className="max-h-36 flex-1 resize-none border-0 bg-transparent py-1 text-sm text-slate-900 placeholder:text-slate-400 focus:outline-none" />
            <button type="submit" disabled={!draft.trim() || pending || tooLong} aria-label="Send"
              className="flex size-8 shrink-0 items-center justify-center rounded-lg bg-indigo-600 text-white hover:bg-indigo-500 disabled:bg-slate-200 disabled:text-slate-400">
              <SendIcon size={16} />
            </button>
          </div>
          <p className={cx('mt-1.5 text-xs', tooLong ? 'text-red-700' : 'text-slate-500')}>
            {tooLong
              ? `Please shorten your question to ${MAX_QUESTION_LENGTH} characters (${draft.length} now).`
              : draft.length > MAX_QUESTION_LENGTH - 100
                ? `${MAX_QUESTION_LENGTH - draft.length} characters left`
                : 'Enter to send · Shift+Enter for a new line'}
          </p>
        </div>
      </form>
    </Shell>
  )
}

// Shown until the answer's first words arrive. The steps advance on a timer: they tell the
// visitor what kind of wait this is, they don't report the pipeline's real progress.
const PREPARING_STEPS = [
  { afterMs: 0, label: 'Reading the documents…' },
  { afterMs: 1200, label: 'Checking the details…' },
  { afterMs: 2600, label: 'Writing the answer…' },
]

function Preparing() {
  const [step, setStep] = useState(0)
  useEffect(() => {
    const timers = PREPARING_STEPS.map((s, i) => setTimeout(() => setStep(i), s.afterMs))
    return () => timers.forEach(clearTimeout)
  }, [])
  return (
    <AssistantBubble>
      <p className="flex items-center gap-2 text-slate-500">
        <span className="flex gap-1" aria-hidden="true">
          {[0, 0.2, 0.4].map((delay) => (
            <span key={delay} className="typing-dot" style={{ animationDelay: `${delay}s` }} />
          ))}
        </span>
        {PREPARING_STEPS[step].label}
      </p>
      <div className="mt-3 space-y-2" aria-hidden="true">
        <div className="skeleton-line" />
        <div className="skeleton-line w-11/12" />
        <div className="skeleton-line w-2/3" />
      </div>
    </AssistantBubble>
  )
}

function AssistantBubble({ children, muted = false }: { children: ReactNode; muted?: boolean }) {
  return (
    <div className={cx('max-w-[85%] rounded-2xl rounded-bl-md px-4 py-3 text-sm',
      muted ? 'bg-white text-slate-600 ring-1 ring-slate-200' : 'bg-slate-100 text-slate-800')}>
      {children}
    </div>
  )
}

function Answer({ response }: { response: AskResponse }) {
  if (response.outcome === 'NOT_IN_KNOWLEDGE_BASE') {
    // A normal outcome, not an error: muted and neutral.
    return (
      <AssistantBubble muted>
        <p className="flex items-center gap-1.5 text-xs font-medium uppercase tracking-wide text-slate-500">
          <InfoIcon size={14} /> Not in the documents
        </p>
        <p className="mt-1.5">{response.answer}</p>
      </AssistantBubble>
    )
  }
  return (
    <AssistantBubble>
      <AnswerText text={response.answer} references={response.references} />
      <SourceList references={response.references} />
      {response.decisionsUsed.length > 0 && <Decisions decisions={response.decisionsUsed} />}
    </AssistantBubble>
  )
}

/** The last few answered questions, oldest first; failed questions are left out. */
function historyFrom(messages: Message[]): ConversationTurn[] {
  const turns: ConversationTurn[] = []
  for (let i = 0; i + 1 < messages.length; i++) {
    const message = messages[i]
    const next = messages[i + 1]
    if (message.role === 'visitor' && next.role === 'assistant') {
      turns.push({ question: message.text, answer: next.response.answer })
    }
  }
  return turns.slice(-MAX_HISTORY_TURNS)
}

/** The rule-engine results behind the answer, collapsed by default. */
function Decisions({ decisions }: { decisions: DecisionResult[] }) {
  return (
    <details className="mt-3 rounded-lg bg-white ring-1 ring-slate-200">
      <summary className="flex cursor-pointer items-center gap-1.5 px-3 py-2 text-xs font-medium text-slate-600 hover:text-slate-900">
        <ScaleIcon size={14} /> How this was decided · {decisions.length} {decisions.length === 1 ? 'rule check' : 'rule checks'}
      </summary>
      <ul className="space-y-2 border-t border-slate-100 px-3 py-2.5">
        {decisions.map((d) => (
          <li key={d.name} className="text-xs">
            <p className="flex flex-wrap items-baseline justify-between gap-x-3">
              <span className="font-medium text-slate-700">{decisionLabel(d.name)}</span>
              <span className={cx('font-semibold', d.status === 'DECIDED' ? 'text-slate-900' : 'text-slate-500')}>{decisionValue(d)}</span>
            </p>
            <p className="mt-0.5 text-slate-500">{d.reason}</p>
          </li>
        ))}
      </ul>
      <p className="border-t border-slate-100 px-3 py-2 text-[11px] text-slate-400">Checked by fixed rules, not by the AI model.</p>
    </details>
  )
}
