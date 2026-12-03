import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react'
import { configureAuth } from '../api/client'
import type { AuthResponse, OrganizationSummary } from '../api/types'

const STORAGE_KEY = 'kda.session'

interface Session {
  accessToken: string
  expiresAt: string
  organization: OrganizationSummary
}

interface AuthState {
  session: Session | null
  /** Why the user was signed out, shown once on the login page. */
  signOutReason: string | null
  signIn: (response: AuthResponse) => void
  signOut: (reason?: string) => void
}

const AuthContext = createContext<AuthState | null>(null)

function isLive(session: Session | null): session is Session {
  return !!session && Date.parse(session.expiresAt) > Date.now()
}

function loadSession(): Session | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    const session = raw ? (JSON.parse(raw) as Session) : null
    return isLive(session) ? session : null
  } catch {
    return null
  }
}

function saveSession(session: Session | null) {
  try {
    if (session) localStorage.setItem(STORAGE_KEY, JSON.stringify(session))
    else localStorage.removeItem(STORAGE_KEY)
  } catch {
    // Storage blocked (private mode): the session just won't survive a reload.
  }
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Session | null>(loadSession)
  const [signOutReason, setSignOutReason] = useState<string | null>(null)

  const signOut = useCallback((reason?: string) => {
    saveSession(null)
    setSession(null)
    setSignOutReason(reason ?? null)
  }, [])

  const signIn = useCallback((response: AuthResponse) => {
    const next = {
      accessToken: response.accessToken,
      expiresAt: response.expiresAt,
      organization: response.organization,
    }
    saveSession(next)
    setSession(next)
    setSignOutReason(null)
  }, [])

  // Keep the API client's token in step, and sign out when the backend rejects it.
  configureAuth(session?.accessToken ?? null,
    () => signOut('Your session has ended. Please log in again.'))

  // Sign out at expiry rather than waiting for the next failed call.
  useEffect(() => {
    if (!session) return
    const remaining = Date.parse(session.expiresAt) - Date.now()
    const timer = window.setTimeout(() => signOut('Your session has ended. Please log in again.'),
      Math.max(0, Math.min(remaining, 2 ** 31 - 1)))
    return () => window.clearTimeout(timer)
  }, [session, signOut])

  // Logging out in one tab logs out the others.
  useEffect(() => {
    const onStorage = (event: StorageEvent) => {
      if (event.key === STORAGE_KEY) setSession(loadSession())
    }
    window.addEventListener('storage', onStorage)
    return () => window.removeEventListener('storage', onStorage)
  }, [])

  const value = useMemo(() => ({ session, signOutReason, signIn, signOut }),
    [session, signOutReason, signIn, signOut])
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth(): AuthState {
  const context = useContext(AuthContext)
  if (!context) throw new Error('useAuth must be used inside <AuthProvider>')
  return context
}
