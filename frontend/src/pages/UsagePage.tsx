import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client'
import type { QuestionFilter, Usage } from '../api/types'
import { RefreshIcon } from '../components/icons'
import { Alert, Badge, Button, Card, PageHeader, PageLoading, cx } from '../components/ui'
import { formatDateTime, formatDay, formatRelative, percent } from '../lib/format'
import { useResource } from '../lib/useResource'

const PAGE = 20
const MAX_QUESTIONS = 100

export function UsagePage() {
  const [list, setList] = useState<{ filter: QuestionFilter; limit: number }>({ filter: 'ALL', limit: PAGE })
  const usage = useResource((signal) => api.usage(signal, list.filter, list.limit))

  // A new filter or "Show more" refetches quietly: the page stays, only the list shows it's updating.
  const [listLoading, setListLoading] = useState(false)
  const firstRender = useRef(true)
  const latest = useRef(0)
  useEffect(() => {
    if (firstRender.current) {
      firstRender.current = false
      return
    }
    const call = ++latest.current
    setListLoading(true)
    void usage.reload(true).finally(() => {
      if (call === latest.current) setListLoading(false)
    })
  }, [list])

  const questions: QuestionListControls = {
    filter: list.filter,
    loading: listLoading,
    setFilter: (filter) => setList({ filter, limit: PAGE }),
    showMore: () => setList((l) => ({ ...l, limit: Math.min(l.limit + PAGE, MAX_QUESTIONS) })),
    atMax: list.limit >= MAX_QUESTIONS,
  }

  return (
    <>
      <PageHeader
        title="Usage"
        description="How visitors are using your assistant."
        actions={usage.data && (
          <Button variant="secondary" size="sm" icon={<RefreshIcon size={16} />} loading={usage.loading}
            onClick={() => usage.reload(true)}>
            Refresh
          </Button>
        )}
      />
      {usage.loading && !usage.data ? (
        <PageLoading label="Loading usage…" />
      ) : !usage.data ? (
        <Alert tone="error" title="Couldn't load usage"
          action={<Button variant="secondary" size="sm" onClick={() => usage.reload()}>Try again</Button>}>
          {usage.error}
        </Alert>
      ) : (
        <UsageView usage={usage.data} questions={questions} />
      )}
    </>
  )
}

interface QuestionListControls {
  filter: QuestionFilter
  loading: boolean
  setFilter: (filter: QuestionFilter) => void
  showMore: () => void
  /** The list is as long as the API allows. */
  atMax: boolean
}

function UsageView({ usage, questions }: { usage: Usage; questions: QuestionListControls }) {
  const { totals } = usage
  const reviewUnanswered = () => {
    questions.setFilter('UNANSWERED')
    document.getElementById('questions')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
  return (
    <div className="space-y-6">
      <dl className="grid gap-4 sm:grid-cols-3">
        <StatTile label="Questions asked" value={totals.questionsAsked} />
        <StatTile label="Answered" value={totals.answered}
          detail={`${percent(totals.answered, totals.questionsAsked)} of questions`} />
        <StatTile label="Couldn't answer" value={totals.unableToAnswer}
          detail="Not in your documents, or the AI service was unavailable"
          action={totals.unableToAnswer > 0 && (
            <button type="button" onClick={reviewUnanswered}
              className="text-xs font-medium text-indigo-600 hover:text-indigo-500">
              Review these questions →
            </button>
          )} />
      </dl>

      {totals.questionsAsked === 0 ? (
        <Card title="No questions yet">
          <p className="text-sm text-slate-600">
            Once visitors start asking, you'll see daily activity and their latest questions here.{' '}
            <Link to="/dashboard/assistant" className="font-medium text-indigo-600 hover:text-indigo-500">Share your assistant</Link> to get started.
          </p>
        </Card>
      ) : (
        <>
          <DailyChart days={usage.days} />
          <RecentQuestions usage={usage} controls={questions} />
        </>
      )}
    </div>
  )
}

function StatTile({ label, value, detail, action }: { label: string; value: number; detail?: string; action?: ReactNode }) {
  return (
    <div className="rounded-xl bg-white px-5 py-4 shadow-sm ring-1 ring-slate-200">
      <dt className="text-sm font-medium text-slate-600">{label}</dt>
      <dd className="mt-1 text-3xl font-semibold tabular-nums tracking-tight text-slate-900">{value.toLocaleString()}</dd>
      {detail && <dd className="mt-1 text-xs text-slate-500">{detail}</dd>}
      {action && <dd className="mt-2">{action}</dd>}
    </div>
  )
}

/** Clean axis maximum and ticks: 0, half, max. */
function axis(max: number): number[] {
  if (max <= 4) return [0, 2, 4]
  const step = 10 ** Math.floor(Math.log10(max / 2))
  const half = Math.ceil(max / 2 / step) * step
  return [0, half, half * 2]
}

function DailyChart({ days }: { days: Usage['days'] }) {
  const [active, setActive] = useState<number | null>(null)
  const [showTable, setShowTable] = useState(false)
  const ticks = axis(Math.max(...days.map((d) => d.answered + d.unableToAnswer), 1))
  const top = ticks[ticks.length - 1]

  return (
    <Card
      title="Questions per day"
      description="Last 14 days (UTC)"
      actions={
        <button type="button" onClick={() => setShowTable((v) => !v)} aria-pressed={showTable}
          className="text-sm font-medium text-indigo-600 hover:text-indigo-500">
          {showTable ? 'Show chart' : 'Show as table'}
        </button>
      }
    >
      <div className="mb-4 flex flex-wrap gap-x-5 gap-y-1 text-sm text-slate-600" aria-hidden={showTable}>
        <span className="inline-flex items-center gap-2"><span className="size-3 rounded-sm bg-series-1" />Answered</span>
        <span className="inline-flex items-center gap-2"><span className="size-3 rounded-sm bg-series-2" />Couldn't answer</span>
      </div>

      {showTable ? (
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead>
              <tr className="border-b border-slate-200 text-left text-slate-600">
                <th scope="col" className="py-2 pr-4 font-medium">Day</th>
                <th scope="col" className="py-2 pr-4 text-right font-medium">Asked</th>
                <th scope="col" className="py-2 pr-4 text-right font-medium">Answered</th>
                <th scope="col" className="py-2 text-right font-medium">Couldn't answer</th>
              </tr>
            </thead>
            <tbody className="tabular-nums">
              {[...days].reverse().map((d) => (
                <tr key={d.date} className="border-b border-slate-100 last:border-0">
                  <th scope="row" className="py-2 pr-4 text-left font-normal text-slate-700">{formatDay(d.date)}</th>
                  <td className="py-2 pr-4 text-right">{d.questionsAsked}</td>
                  <td className="py-2 pr-4 text-right">{d.answered}</td>
                  <td className="py-2 text-right">{d.unableToAnswer}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <div className="flex gap-3">
          {/* Y axis labels */}
          <div className="relative h-48 w-6 shrink-0 text-right text-xs tabular-nums text-slate-500" aria-hidden="true">
            {ticks.map((t) => (
              <span key={t} className="absolute right-0" style={{ bottom: `${(t / top) * 100}%`, transform: 'translateY(50%)' }}>{t}</span>
            ))}
          </div>
          <div className="min-w-0 flex-1">
            <div className="relative h-48">
              {/* Hairline gridlines */}
              {ticks.map((t) => (
                <div key={t} className={cx('absolute inset-x-0 h-px', t === 0 ? 'bg-slate-300' : 'bg-slate-100')}
                  style={{ bottom: `${(t / top) * 100}%` }} aria-hidden="true" />
              ))}
              <ul className="absolute inset-0 flex" aria-label="Questions per day, last 14 days">
                {days.map((d, i) => {
                  const total = d.answered + d.unableToAnswer
                  const label = `${formatDay(d.date)}: ${d.questionsAsked} asked, ${d.answered} answered, ${d.unableToAnswer} couldn't answer`
                  return (
                    <li key={d.date} className="relative flex h-full flex-1 justify-center"
                      tabIndex={0} aria-label={label}
                      onMouseEnter={() => setActive(i)} onMouseLeave={() => setActive(null)}
                      onFocus={() => setActive(i)} onBlur={() => setActive(null)}>
                      {/* Stack: answered at the baseline, couldn't-answer above, 2px surface gap, rounded data end. */}
                      <div className="flex h-full w-full max-w-6 flex-col-reverse gap-[2px] px-[3px]">
                        {d.answered > 0 && (
                          <div className={cx('w-full bg-series-1', d.unableToAnswer === 0 && 'rounded-t-[4px]', active === i && 'brightness-110')}
                            style={{ height: `calc(${(d.answered / top) * 100}% - ${d.unableToAnswer > 0 ? 1 : 0}px)` }} />
                        )}
                        {d.unableToAnswer > 0 && (
                          <div className={cx('w-full rounded-t-[4px] bg-series-2', active === i && 'brightness-110')}
                            style={{ height: `calc(${(d.unableToAnswer / top) * 100}% - ${d.answered > 0 ? 1 : 0}px)` }} />
                        )}
                      </div>
                      {active === i && (
                        <div role="tooltip" className="pointer-events-none absolute z-10 w-max rounded-lg bg-slate-900 px-3 py-2 text-xs text-white shadow-lg"
                          style={{
                            bottom: `calc(${Math.min((total / top) * 100, 100)}% + 8px)`,
                            ...(i < 3 ? { left: 0 } : i > days.length - 4 ? { right: 0 } : { left: '50%', transform: 'translateX(-50%)' }),
                          }}>
                          <p className="font-medium">{formatDay(d.date)}</p>
                          <p className="mt-1 flex items-center gap-1.5"><span className="size-2 rounded-sm bg-series-1" />{d.answered} answered</p>
                          <p className="flex items-center gap-1.5"><span className="size-2 rounded-sm bg-series-2" />{d.unableToAnswer} couldn't answer</p>
                        </div>
                      )}
                    </li>
                  )
                })}
              </ul>
            </div>
            {/* X axis: first, middle and last day */}
            <div className="mt-2 flex justify-between text-xs text-slate-500" aria-hidden="true">
              <span>{formatDay(days[0].date)}</span>
              <span>{formatDay(days[Math.floor(days.length / 2)].date)}</span>
              <span>{formatDay(days[days.length - 1].date)}</span>
            </div>
          </div>
        </div>
      )}
    </Card>
  )
}

const OUTCOMES = {
  ANSWERED: { tone: 'green', label: 'Answered' },
  NOT_IN_KNOWLEDGE_BASE: { tone: 'slate', label: 'Not in documents' },
  FAILED: { tone: 'red', label: 'Error' },
} as const

const FILTERS: { value: QuestionFilter; label: string; shortLabel?: string; count: (t: Usage['totals']) => number }[] = [
  { value: 'ALL', label: 'All', count: (t) => t.questionsAsked },
  { value: 'UNANSWERED', label: "Couldn't answer", shortLabel: 'Unanswered', count: (t) => t.unableToAnswer },
  { value: 'ANSWERED', label: 'Answered', count: (t) => t.answered },
]

const DESCRIPTIONS: Record<QuestionFilter, string> = {
  ALL: 'The latest questions visitors asked.',
  UNANSWERED: "Questions visitors didn't get an answer to, newest first.",
  ANSWERED: 'Questions the assistant answered, newest first.',
}

const EMPTY: Record<QuestionFilter, string> = {
  ALL: 'No questions yet.',
  UNANSWERED: 'Every question so far has been answered.',
  ANSWERED: 'No questions have been answered yet.',
}

function RecentQuestions({ usage, controls }: { usage: Usage; controls: QuestionListControls }) {
  const items = usage.recentQuestions
  // While a new filter loads, the list still holds the previous filter's questions.
  const filter = usage.questionFilter
  const notInDocuments = items.some((q) => q.outcome === 'NOT_IN_KNOWLEDGE_BASE')
  const failed = items.some((q) => q.outcome === 'FAILED')

  return (
    <section id="questions" className="scroll-mt-20 lg:scroll-mt-6">
      <Card
        title="Questions"
        description={DESCRIPTIONS[filter]}
        actions={
          <div role="group" aria-label="Show questions" className="grid w-full grid-cols-3 rounded-lg bg-slate-100 p-1 sm:inline-flex sm:w-auto">
            {FILTERS.map((f) => {
              const active = controls.filter === f.value
              return (
                <button key={f.value} type="button" aria-pressed={active} onClick={() => controls.setFilter(f.value)}
                  className={cx(
                    'inline-flex items-center justify-center gap-1 whitespace-nowrap rounded-md px-1.5 py-1.5 text-xs font-medium transition-colors sm:gap-1.5 sm:px-3 sm:text-sm',
                    'focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-indigo-600',
                    active ? 'bg-white text-slate-900 shadow-sm' : 'text-slate-600 hover:text-slate-900',
                  )}>
                  {f.shortLabel ? (
                    <>
                      <span className="sm:hidden">{f.shortLabel}</span>
                      <span className="hidden sm:inline">{f.label}</span>
                    </>
                  ) : f.label}
                  <span className={cx('rounded-full px-1.5 text-xs tabular-nums',
                    active ? 'bg-slate-100 text-slate-700' : 'bg-slate-200/70 text-slate-600')}>
                    {f.count(usage.totals).toLocaleString()}
                  </span>
                </button>
              )
            })}
          </div>
        }
      >
        <div aria-busy={controls.loading} className={cx('transition-opacity', controls.loading && 'opacity-60')}>
          {(notInDocuments || failed) && filter !== 'ANSWERED' && (
            <div className="mb-4">
              <Alert tone="info">
                {notInDocuments && (
                  <>Questions marked “Not in documents” show gaps in your knowledge base: consider uploading a document that covers them. </>
                )}
                {failed && filter === 'UNANSWERED' && (
                  <>Questions marked “Error” failed because the AI service was unavailable, not because of your documents.</>
                )}
              </Alert>
            </div>
          )}

          {items.length === 0 ? (
            <p className="py-6 text-center text-sm text-slate-600">{EMPTY[filter]}</p>
          ) : (
            <ul className="-my-3 divide-y divide-slate-100">
              {items.map((q, i) => (
                <li key={`${q.askedAt}-${i}`} className="py-3">
                  <div className="flex flex-wrap items-start justify-between gap-x-4 gap-y-1">
                    <p className="min-w-0 flex-1 basis-60 text-sm font-medium text-slate-900">{q.question}</p>
                    <div className="flex items-center gap-3">
                      <Badge tone={OUTCOMES[q.outcome].tone}>{OUTCOMES[q.outcome].label}</Badge>
                      <time dateTime={q.askedAt} title={formatDateTime(q.askedAt)} className="whitespace-nowrap text-xs text-slate-500">
                        {formatRelative(q.askedAt)}
                      </time>
                    </div>
                  </div>
                  {q.references.length > 0 && (
                    <p className="mt-1 text-xs text-slate-500">
                      Sources: {q.references.map((r) => `${r.number ? `[${r.number}] ` : ''}${r.document} — Page ${r.page}`).join(' · ')}
                    </p>
                  )}
                  {q.outcome === 'FAILED' ? (
                    <p className="mt-1 text-xs text-slate-500">The AI service was unavailable, so the visitor saw an error message.</p>
                  ) : q.answer && (
                    <details className="group mt-1">
                      <summary className="cursor-pointer text-xs font-medium text-indigo-600 hover:text-indigo-500">Show answer</summary>
                      <p className="mt-2 whitespace-pre-wrap rounded-lg bg-slate-50 p-3 text-sm text-slate-700">{q.answer}</p>
                    </details>
                  )}
                </li>
              ))}
            </ul>
          )}

          {items.length > 0 && (
            <div className="mt-4 flex flex-wrap items-center justify-between gap-3 border-t border-slate-100 pt-4 text-xs text-slate-500">
              <span>Showing the latest {items.length.toLocaleString()}</span>
              {usage.moreQuestions && (controls.atMax ? (
                <span>Only the latest {MAX_QUESTIONS} are listed here.</span>
              ) : (
                <Button variant="secondary" size="sm" onClick={controls.showMore} loading={controls.loading}>
                  Show more
                </Button>
              ))}
            </div>
          )}
          <p className="sr-only" role="status">{controls.loading ? 'Updating questions…' : ''}</p>
        </div>
      </Card>
    </section>
  )
}
