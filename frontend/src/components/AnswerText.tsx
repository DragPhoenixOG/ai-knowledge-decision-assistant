import type { ReactNode } from 'react'
import type { Reference } from '../api/types'
import { FileIcon } from './icons'
import { cx } from './ui'

type Block = { kind: 'p'; lines: string[] } | { kind: 'ul' | 'ol'; items: string[] }

/**
 * An answer's light formatting: paragraphs, "- " and "1. " lists, **bold**, and citation
 * markers such as [1] that link to the cited page. The model's text is never treated as HTML:
 * it is split into React elements, so markup in it shows as plain text.
 *
 * While `streaming`, the text is still being written: a caret marks where it is growing, and a
 * "**" that hasn't been closed yet already shows as bold.
 */
export function AnswerText({ text, references, streaming = false }: {
  text: string
  references: Reference[]
  streaming?: boolean
}) {
  const byNumber = new Map(references.filter((r) => r.number > 0).map((r) => [r.number, r]))
  const blocks = parseBlocks(text)
  const caret = (i: number, j: number, count: number) =>
    streaming && i === blocks.length - 1 && j === count - 1 ? <Caret /> : null
  return (
    <div className="space-y-2 leading-relaxed">
      {blocks.map((block, i) => {
        if (block.kind === 'p') {
          return (
            <p key={i}>
              {block.lines.map((line, j) => (
                <span key={j}>{j > 0 && <br />}{inline(line, byNumber, streaming)}{caret(i, j, block.lines.length)}</span>
              ))}
            </p>
          )
        }
        const List = block.kind
        return (
          <List key={i} className={cx('space-y-1 pl-5', block.kind === 'ul' ? 'list-disc' : 'list-decimal')}>
            {block.items.map((item, j) => (
              <li key={j} className="pl-0.5">{inline(item, byNumber, streaming)}{caret(i, j, block.items.length)}</li>
            ))}
          </List>
        )
      })}
      {streaming && blocks.length === 0 && <Caret />}
    </div>
  )
}

/** Where the answer is being written. */
function Caret() {
  return <span aria-hidden="true" className="ml-0.5 inline-block h-3.5 w-1.5 translate-y-0.5 animate-pulse rounded-sm bg-indigo-500" />
}

/** The numbered sources under an answer; each opens the PDF at the cited page. */
export function SourceList({ references }: { references: Reference[] }) {
  if (references.length === 0) return null
  return (
    <div className="mt-3 border-t border-slate-200 pt-2.5">
      <p className="text-xs font-medium text-slate-500">Sources</p>
      <ol className="mt-1.5 space-y-1">
        {references.map((r, i) => {
          const number = r.number || i + 1
          const label = (
            <>
              <span className="flex size-5 shrink-0 items-center justify-center rounded bg-indigo-100 text-[11px] font-semibold text-indigo-700">{number}</span>
              <FileIcon size={13} className="shrink-0 text-slate-400" />
              <span className="truncate">{r.title || r.document}</span>
              <span className="shrink-0 text-slate-400">· p. {r.page}</span>
            </>
          )
          const url = safeUrl(r.url)
          return (
            <li key={`${r.document}-${r.page}`}>
              {url ? (
                <a href={url} target="_blank" rel="noopener noreferrer" title={`Open ${r.document} at page ${r.page}`}
                  className="flex items-center gap-1.5 rounded-md px-1 py-0.5 text-xs font-medium text-slate-700 hover:bg-white hover:text-indigo-700">
                  {label}
                </a>
              ) : (
                <span className="flex items-center gap-1.5 px-1 py-0.5 text-xs font-medium text-slate-700">{label}</span>
              )}
            </li>
          )
        })}
      </ol>
    </div>
  )
}

export function parseBlocks(text: string): Block[] {
  const blocks: Block[] = []
  let current = null as Block | null
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim()
    if (!line) {
      current = null
      continue
    }
    const item = /^(?:[-*•]|(\d+)[.)])\s+(.*)$/.exec(line)
    if (item) {
      const kind = item[1] ? 'ol' : 'ul'
      if (current?.kind !== kind) {
        current = { kind, items: [] }
        blocks.push(current)
      }
      current.items.push(item[2])
    } else {
      if (current?.kind !== 'p') {
        current = { kind: 'p', lines: [] }
        blocks.push(current)
      }
      current.lines.push(line)
    }
  }
  return blocks
}

function inline(text: string, references: Map<number, Reference>, streaming = false): ReactNode[] {
  const out: ReactNode[] = []
  const token = /\*\*(.+?)\*\*|\[(\d+)\]/g
  let last = 0
  for (let match = token.exec(text); match; match = token.exec(text)) {
    if (match.index > last) out.push(text.slice(last, match.index))
    if (match[1] !== undefined) {
      out.push(<strong key={match.index} className="font-semibold text-slate-900">{match[1]}</strong>)
    } else {
      const ref = references.get(Number(match[2]))
      const url = safeUrl(ref?.url)
      out.push(ref && url ? (
        <a key={match.index} href={url} target="_blank" rel="noopener noreferrer"
          title={`${ref.title || ref.document}, page ${ref.page}`}
          className="mx-0.5 inline-flex h-4 min-w-4 -translate-y-1 items-center justify-center rounded bg-indigo-100 px-1 align-baseline text-[10px] font-semibold leading-none text-indigo-700 no-underline hover:bg-indigo-600 hover:text-white">
          {ref.number}
        </a>
      ) : match[0])
    }
    last = token.lastIndex
  }
  const rest = text.slice(last)
  const openBold = streaming ? rest.indexOf('**') : -1
  if (openBold >= 0) {
    // Bold that is still being written: show it as bold now rather than as "**".
    if (openBold > 0) out.push(rest.slice(0, openBold))
    out.push(<strong key="open" className="font-semibold text-slate-900">{rest.slice(openBold + 2)}</strong>)
  } else if (rest) {
    out.push(rest)
  }
  return out
}

/** Only web links are followed; anything else (javascript:, data:) is ignored. */
function safeUrl(url: string | null | undefined): string | null {
  return url && /^https?:\/\//i.test(url) ? url : null
}
