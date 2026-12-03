import { useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { ApiError, api } from '../api/client'
import { useAuth } from '../auth/AuthContext'
import { Alert, Button, TextField } from '../components/ui'
import { AuthLayout } from './AuthLayout'

export function LoginPage() {
  const { signIn, signOutReason } = useAuth()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (!email.trim() || !password) {
      setError('Enter your email and password.')
      return
    }
    setSubmitting(true)
    setError(null)
    try {
      // GuestOnly then redirects to the page the user came from.
      signIn(await api.login(email.trim(), password))
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Something went wrong. Please try again.')
      setSubmitting(false)
    }
  }

  return (
    <AuthLayout
      title="Log in to your dashboard"
      subtitle="Manage your knowledge base and your assistant."
      footer={<>New here? <Link to="/register" className="font-medium text-indigo-600 hover:text-indigo-500">Create an organization account</Link></>}
    >
      <form onSubmit={submit} className="space-y-5" noValidate>
        {signOutReason && !error && <Alert tone="info">{signOutReason}</Alert>}
        {error && <Alert tone="error">{error}</Alert>}
        <TextField label="Email" type="email" autoComplete="email" value={email}
          onChange={(e) => setEmail(e.target.value)} required autoFocus />
        <TextField label="Password" type="password" autoComplete="current-password" value={password}
          onChange={(e) => setPassword(e.target.value)} required />
        <Button type="submit" className="w-full" loading={submitting}>
          {submitting ? 'Logging in…' : 'Log in'}
        </Button>
      </form>
    </AuthLayout>
  )
}
