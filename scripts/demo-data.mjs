#!/usr/bin/env node
// Loads the test data into a running backend and asks the test questions.
//
//   node scripts/demo-data.mjs setup            # create all demo organizations, upload their PDFs
//   node scripts/demo-data.mjs setup vickys     # only this one (keys from test-questions.json)
//   node scripts/demo-data.mjs ask              # ask every question in test-data/test-questions.json
//   node scripts/demo-data.mjs ask D1 A5 A7 B3  # ask only these
//
// Vicky's Restro (vickys) is the main demo organization and is listed first. Acme (acme) and
// Globex (globex) are the original two, kept for their multi-condition decision questions.
//
// Options: --api <url> (default $API_BASE_URL or http://localhost:8080), --full (print whole
// answers). Needs Node 20+ and nothing else. `setup` is idempotent: it logs in if the
// organization exists, and skips documents that are already READY.

import { readdir, readFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const TEST_DATA = path.join(ROOT, 'test-data')

const args = process.argv.slice(2)
const option = (name) => {
  const i = args.indexOf(name)
  if (i === -1) return undefined
  const value = args[i + 1]
  args.splice(i, 2)
  return value
}
const flag = (name) => {
  const i = args.indexOf(name)
  if (i !== -1) args.splice(i, 1)
  return i !== -1
}
const API = (option('--api') ?? process.env.API_BASE_URL ?? 'http://localhost:8080').replace(/\/+$/, '')
const FULL = flag('--full')
const [command, ...ids] = args

const spec = JSON.parse(await readFile(path.join(TEST_DATA, 'test-questions.json'), 'utf8'))

// ------------------------------------------------------------------ HTTP

async function call(method, url, { body, token, form } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  let response
  try {
    response = await fetch(API + url, { method, headers, body: form ?? (body === undefined ? undefined : JSON.stringify(body)) })
  } catch (e) {
    throw new Error(`Can't reach the backend at ${API} (${e.cause?.code ?? e.message}). Is it running?`)
  }
  const text = await response.text()
  const data = text ? JSON.parse(text) : null
  return { status: response.status, data }
}

async function expectOk(promise, what) {
  const { status, data } = await promise
  if (status < 200 || status > 299) {
    throw new Error(`${what} failed: HTTP ${status} ${data?.error ?? ''} ${data?.message ?? ''}`.trim())
  }
  return data
}

/** Logs in, or registers the organization if it doesn't exist yet. Returns a JWT. */
async function signIn(org, { register }) {
  const login = await call('POST', '/api/auth/login', { body: { email: org.email, password: org.password } })
  if (login.status === 200) return login.data.accessToken
  if (login.status === 401 && register) {
    const created = await expectOk(call('POST', '/api/auth/register',
      { body: { organizationName: org.name, email: org.email, password: org.password } }), `Registering ${org.name}`)
    console.log(`  registered ${org.name}`)
    return created.accessToken
  }
  throw new Error(`Logging in as ${org.email} failed (HTTP ${login.status}). Run "setup" first.`)
}

// ------------------------------------------------------------------ setup

async function setup() {
  const unknown = ids.filter((id) => !spec.organizations[id])
  if (unknown.length) {
    throw new Error(`Unknown organization ${unknown.join(', ')}; use ${Object.keys(spec.organizations).join(' or ')}`)
  }
  console.log(`Loading test data into ${API}\n`)
  for (const [key, org] of Object.entries(spec.organizations).filter(([key]) => !ids.length || ids.includes(key))) {
    console.log(`${org.name} (${key}, test-data/${org.folder}/)`)
    const jwt = await signIn(org, { register: true })
    const existing = (await expectOk(call('GET', '/api/dashboard/documents', { token: jwt }), 'Listing documents')).documents
    const files = (await readdir(path.join(TEST_DATA, org.folder))).filter((f) => f.endsWith('.pdf')).sort()
    for (const file of files) {
      const current = existing.find((d) => d.filename === file)
      if (current?.status === 'READY') {
        console.log(`  ${file}: already READY (${current.pageCount} pages, ${current.chunkCount} chunks)`)
        continue
      }
      if (current) {
        await expectOk(call('DELETE', `/api/dashboard/documents/${current.id}`, { token: jwt }), `Deleting ${file}`)
      }
      const form = new FormData()
      const bytes = await readFile(path.join(TEST_DATA, org.folder, file))
      form.append('file', new Blob([bytes], { type: 'application/pdf' }), file)
      const doc = await expectOk(call('POST', '/api/dashboard/documents', { token: jwt, form }), `Uploading ${file}`)
      const detail = doc.status === 'READY' ? `${doc.pageCount} pages, ${doc.chunkCount} chunks` : doc.errorMessage
      console.log(`  ${file}: ${doc.status} (${detail})`)
    }
    const assistant = await expectOk(call('GET', '/api/dashboard/assistant', { token: jwt }), 'Reading the assistant')
    console.log(`  dashboard login: ${org.email} / ${org.password}`)
    console.log(`  assistant URL:   ${assistant.publicUrl}\n`)
  }
}

// ------------------------------------------------------------------ ask

function describeDecision(d) {
  const value = d.status === 'DECIDED' ? JSON.stringify(d.value) : d.status
  return `${d.name} = ${value}  [${d.rule ?? 'no rule'}] ${d.reason ?? ''}`
}

// The fake LLM prefixes every offline answer with one of these two markers (see FakeLlmClient).
const OFFLINE_ANSWER_PREFIXES = ['[Offline test answer]', '[Offline test answer from the decisions]']
const isOffline = (answer) => OFFLINE_ANSWER_PREFIXES.some((p) => answer.startsWith(p))

/** Compares a response with the question's expectations. Returns a list of differences. */
function check(q, response, orgFiles) {
  const differences = []
  const expect = q.expect
  if (response.outcome !== expect.outcome) {
    differences.push(`outcome ${response.outcome}, expected ${expect.outcome}`)
  }
  const cited = response.references.map((r) => r.document)
  const foreign = cited.filter((d) => !orgFiles.includes(d))
  if (foreign.length) differences.push(`ISOLATION: cites another organization's document ${foreign.join(', ')}`)
  if (expect.documents.length && !cited.some((d) => expect.documents.includes(d))) {
    differences.push(`cites ${cited.join(', ') || 'nothing'}, expected one of ${expect.documents.join(', ')}`)
  }
  const used = new Map(response.decisionsUsed.map((d) => [d.name, d]))
  for (const [name, expected] of Object.entries(expect.decisions)) {
    const d = used.get(name)
    if (!d) {
      differences.push(`decision ${name} not used (expected ${JSON.stringify(expected)})`)
    } else if ((d.status === 'DECIDED' ? d.value : d.status) !== expected) {
      differences.push(`decision ${name} = ${d.status === 'DECIDED' ? JSON.stringify(d.value) : d.status}, expected ${JSON.stringify(expected)}`)
    }
  }
  if (expect.outcome === 'NOT_IN_KNOWLEDGE_BASE' && response.decisionsUsed.length) {
    differences.push('decisions returned with a "not in the knowledge base" answer')
  }
  // The offline fakes quote an excerpt instead of answering, so their wording isn't checked.
  if (!isOffline(response.answer)) {
    for (const text of expect.mentions) {
      if (!response.answer.toLowerCase().includes(text.toLowerCase())) differences.push(`answer doesn't mention "${text}"`)
    }
  }
  return differences
}

async function ask() {
  const selected = spec.questions.filter((q) => !ids.length || ids.includes(q.id))
  if (!selected.length) throw new Error(`No questions with IDs ${ids.join(', ')}`)

  const tokens = {}
  const files = {}
  for (const [key, org] of Object.entries(spec.organizations)) {
    const jwt = await signIn(org, { register: false })
    tokens[key] = (await expectOk(call('GET', '/api/dashboard/assistant', { token: jwt }), 'Reading the assistant')).token
    files[key] = (await readdir(path.join(TEST_DATA, org.folder))).filter((f) => f.endsWith('.pdf'))
  }

  const differing = []
  let offline = false
  for (const q of selected) {
    const org = spec.organizations[q.org]
    const started = Date.now()
    const { status, data } = await call('POST', '/api/ask', { body: { assistantToken: tokens[q.org], question: q.question } })
    const seconds = ((Date.now() - started) / 1000).toFixed(1)
    console.log(`\n${q.id}  ${org.name} · ${q.category}`)
    console.log(`Q: ${q.question}`)
    if (status !== 200) {
      console.log(`-> HTTP ${status} ${data?.error}: ${data?.message}`)
      differing.push(q.id)
      continue
    }
    offline ||= isOffline(data.answer)
    const refs = data.references.map((r) => `${r.document} p${r.page}`).join(', ') || 'no references'
    console.log(`-> ${data.outcome} · ${refs} · ${seconds} s`)
    for (const d of data.decisionsUsed) console.log(`   ${describeDecision(d)}`)
    const answer = data.answer.replace(/\s+/g, ' ')
    console.log(`   answer: ${FULL || answer.length <= 280 ? answer : answer.slice(0, 280) + '...'}`)
    const differences = check(q, data, files[q.org])
    if (differences.length) {
      differing.push(q.id)
      for (const d of differences) console.log(`   DIFFERS: ${d}`)
    } else {
      console.log('   as expected')
    }
  }
  console.log(`\n${selected.length - differing.length}/${selected.length} as expected` +
    (differing.length ? `; check ${differing.join(', ')} (see test-data/test-questions.md)` : ''))
  if (offline) {
    console.log('These answers came from the offline fakes (spring-boot:test-run). Their wording is not checked, and\n' +
      'their retrieval is a bag-of-words stand-in for Titan, so only isolation and the decision values are\n' +
      'meaningful here. Run against the real app for the full comparison.')
  }
  // An LLM's wording varies; "DIFFERS" is for a person to review, except isolation, which must never differ.
  process.exitCode = differing.length ? 1 : 0
}

try {
  if (command === 'setup') await setup()
  else if (command === 'ask') await ask()
  else {
    console.log('Usage: node scripts/demo-data.mjs setup [vickys|acme|globex] | ask [IDs...] [--api URL] [--full]')
    process.exitCode = 2
  }
} catch (e) {
  console.error(`Error: ${e.message}`)
  process.exitCode = 1
}
