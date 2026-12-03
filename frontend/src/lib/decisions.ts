import type { DecisionResult } from '../api/types'

const NAMES: Record<string, string> = {
  merit_eligibility: 'Merit scholarship eligibility',
  policy_category: 'Policy category',
  scholarship_strength: 'Scholarship application strength',
}

export function decisionLabel(name: string): string {
  return NAMES[name] ?? name.replace(/_/g, ' ').replace(/^./, (c) => c.toUpperCase())
}

/** The decision's value in words: "Not eligible", "Financial", "66 / 100". */
export function decisionValue(decision: DecisionResult): string {
  if (decision.status === 'INSUFFICIENT_FACTS') return 'Needs more details'
  if (decision.status === 'ERROR') return 'Could not be checked'
  const { value, type } = decision
  if (type === 'BOOLEAN') {
    if (decision.name === 'merit_eligibility') return value ? 'Eligible' : 'Not eligible'
    return value ? 'Yes' : 'No'
  }
  if (type === 'SCORE') return `${value} / 100`
  if (typeof value === 'string') return value.charAt(0) + value.slice(1).toLowerCase()
  return String(value)
}
