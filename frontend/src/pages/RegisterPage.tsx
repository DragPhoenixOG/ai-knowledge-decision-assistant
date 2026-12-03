import { useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { ApiError, api } from '../api/client'
import { useAuth } from '../auth/AuthContext'
import { Alert, Button, TextField } from '../components/ui'
import { AuthLayout } from './AuthLayout'
import { markNewAccount } from './KnowledgeBasePage'

interface FieldErrors {
  organizationName?: string
  email?: string
  password?: string
}

function validate(organizationName: string, email: string, password: string): FieldErrors {
  const errors: FieldErrors = {}
  if (!organizationName.trim()) errors.organizationName = 'Enter your organization’s name.'
  else if (organizationName.trim().length > 200) errors.organizationName = 'Use at most 200 characters.'
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim())) errors.email = 'Enter a valid email address.'
  if (password.length < 8) errors.password = 'Use at least 8 characters.'
  else if (new TextEncoder().encode(password).length > 72) errors.password = 'Use at most 72 characters.'
  return errors
}

export function RegisterPage() {
  const { signIn } = useAuth()
  const [organizationName, setOrganizationName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({})
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    const errors = validate(organizationName, email, password)
    setFieldErrors(errors)
    if (Object.keys(errors).length > 0) return
    setSubmitting(true)
    setError(null)
    try {
      const response = await api.register(organizationName.trim(), email.trim(), password)
      markNewAccount()
      signIn(response) // GuestOnly redirects to the dashboard
    } catch (e) {
      if (e instanceof ApiError && e.code === 'EMAIL_ALREADY_REGISTERED') {
        setFieldErrors({ email: e.message })
      } else {
        setError(e instanceof ApiError ? e.message : 'Something went wrong. Please try again.')
      }
      setSubmitting(false)
    }
  }

  return (
    <AuthLayout
      title="Create your organization"
      subtitle="Upload your documents and get an AI assistant that answers from them."
      footer={<>Already have an account? <Link to="/login" className="font-medium text-indigo-600 hover:text-indigo-500">Log in</Link></>}
    >
      <form onSubmit={submit} className="space-y-5" noValidate>
        {error && <Alert tone="error">{error}</Alert>}
        <TextField label="Organization name" autoComplete="organization" value={organizationName}
          onChange={(e) => setOrganizationName(e.target.value)} error={fieldErrors.organizationName}
          hint="Visitors see this name in your assistant." autoFocus />
        <TextField label="Email" type="email" autoComplete="email" value={email}
          onChange={(e) => setEmail(e.target.value)} error={fieldErrors.email} />
        <TextField label="Password" type="password" autoComplete="new-password" value={password}
          onChange={(e) => setPassword(e.target.value)} error={fieldErrors.password} hint="At least 8 characters." />
        <Button type="submit" className="w-full" loading={submitting}>
          {submitting ? 'Creating account…' : 'Create account'}
        </Button>
      </form>
    </AuthLayout>
  )
}
