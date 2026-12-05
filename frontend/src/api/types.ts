// Shapes of the backend's JSON. Kept in one place so a backend change shows up as a type error.

export interface OrganizationSummary {
  id: string
  name: string
  email: string
}

export interface AuthResponse {
  accessToken: string
  tokenType: string
  expiresAt: string
  organization: OrganizationSummary
}

export interface Account {
  id: string
  name: string
  email: string
  createdAt: string
}

export type DocumentStatus = 'PROCESSING' | 'READY' | 'FAILED'

export interface DocumentView {
  id: string
  filename: string
  pageCount: number | null
  sizeBytes: number
  status: DocumentStatus
  errorMessage: string | null
  uploadedAt: string
  chunkCount: number
}

export interface Limits {
  documentCount: number
  maxDocuments: number
  maxPages: number
  maxFileSizeBytes: number
}

export interface DocumentList {
  documents: DocumentView[]
  limits: Limits
}

export interface AssistantView {
  token: string
  publicUrl: string
  widgetScriptUrl: string
  embed: { script: string; iframe: string }
  createdAt: string
  regeneratedAt: string | null
}

/** A cited page. Answers point at it with a marker such as "[1]". */
export interface Reference {
  /** The marker's number; 0 in answers logged before references were numbered. */
  number: number
  document: string
  /** Readable name, e.g. "Booking and Cancellation Policy"; null in older logged answers. */
  title: string | null
  page: number
  /** Opens the PDF at the page; null in older logged answers. */
  url: string | null
}

/** One earlier exchange, sent with a follow-up question so the assistant can read it in context. */
export interface ConversationTurn {
  question: string
  answer: string
}

export type DecisionStatus = 'DECIDED' | 'INSUFFICIENT_FACTS' | 'ERROR'

export interface DecisionResult {
  name: string
  type: 'BOOLEAN' | 'CHOICE' | 'SCORE'
  status: DecisionStatus
  value: boolean | string | number | null
  reason: string
  factsUsed: Record<string, unknown>
  missingFacts: string[]
  rule: string
}

export type AskOutcome = 'ANSWERED' | 'NOT_IN_KNOWLEDGE_BASE'

export interface AskResponse {
  answer: string
  outcome: AskOutcome
  references: Reference[]
  decisionsUsed: DecisionResult[]
}

/** The answer while it is being written: the whole text so far, and the pages cited so far. */
export interface AnswerSoFar {
  text: string
  references: Reference[]
}

export interface PublicAssistantInfo {
  organizationName: string
}

export type QaOutcome = 'ANSWERED' | 'NOT_IN_KNOWLEDGE_BASE' | 'FAILED'

/** Which questions the Usage page lists; UNANSWERED is NOT_IN_KNOWLEDGE_BASE and FAILED. */
export type QuestionFilter = 'ALL' | 'ANSWERED' | 'UNANSWERED'

export interface Usage {
  totals: { questionsAsked: number; answered: number; unableToAnswer: number }
  days: { date: string; questionsAsked: number; answered: number; unableToAnswer: number }[]
  /** The filter the question list was made with; the totals and days always count every question. */
  questionFilter: QuestionFilter
  /** Whether more questions match the filter than were listed. */
  moreQuestions: boolean
  recentQuestions: {
    question: string
    outcome: QaOutcome
    answer: string | null
    references: Reference[]
    askedAt: string
  }[]
}
