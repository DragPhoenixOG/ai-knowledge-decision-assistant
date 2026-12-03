import { useEffect, useState } from 'react'
import { NavLink, Outlet, useLocation } from 'react-router'
import { api } from '../api/client'
import { useAuth } from '../auth/AuthContext'
import { BookIcon, ChartIcon, ChatIcon, CloseIcon, Logo, LogoutIcon, MenuIcon } from '../components/icons'
import { cx } from '../components/ui'

const NAV = [
  { to: '/dashboard/knowledge-base', label: 'Knowledge base', Icon: BookIcon },
  { to: '/dashboard/assistant', label: 'Assistant', Icon: ChatIcon },
  { to: '/dashboard/usage', label: 'Usage', Icon: ChartIcon },
]

function Sidebar({ onNavigate }: { onNavigate?: () => void }) {
  const { session, signOut } = useAuth()
  return (
    <div className="flex h-full flex-col">
      <div className="flex items-center gap-2.5 px-5 py-5">
        <Logo />
        <span className="text-sm font-semibold text-slate-900">Knowledge Assistant</span>
      </div>
      <nav aria-label="Dashboard" className="flex-1 space-y-1 px-3">
        {NAV.map(({ to, label, Icon }) => (
          <NavLink key={to} to={to} onClick={onNavigate}
            className={({ isActive }) => cx(
              'flex items-center gap-3 rounded-lg px-3 py-2 text-sm font-medium transition-colors',
              isActive ? 'bg-indigo-50 text-indigo-700' : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900',
            )}>
            <Icon />
            {label}
          </NavLink>
        ))}
      </nav>
      <div className="border-t border-slate-200 p-3">
        <div className="px-3 py-2">
          <p className="truncate text-sm font-medium text-slate-900" title={session?.organization.name}>{session?.organization.name}</p>
          <p className="truncate text-xs text-slate-500" title={session?.organization.email}>{session?.organization.email}</p>
        </div>
        <button type="button" onClick={() => signOut()}
          className="mt-1 flex w-full items-center gap-3 rounded-lg px-3 py-2 text-sm font-medium text-slate-600 hover:bg-slate-100 hover:text-slate-900">
          <LogoutIcon />
          Log out
        </button>
      </div>
    </div>
  )
}

export function DashboardLayout() {
  const [menuOpen, setMenuOpen] = useState(false)
  const location = useLocation()

  // Confirms the stored session with the backend; a rejected token signs out (see api client).
  useEffect(() => {
    const controller = new AbortController()
    api.me(controller.signal).catch(() => undefined)
    return () => controller.abort()
  }, [])

  useEffect(() => setMenuOpen(false), [location.pathname])

  return (
    <div className="min-h-dvh lg:flex">
      <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-4 focus:top-4 focus:z-50 focus:rounded-lg focus:bg-white focus:px-3 focus:py-2 focus:shadow">
        Skip to content
      </a>

      {/* Desktop sidebar */}
      <aside className="hidden w-64 shrink-0 border-r border-slate-200 bg-white lg:block">
        <div className="sticky top-0 h-dvh"><Sidebar /></div>
      </aside>

      {/* Mobile top bar + drawer */}
      <header className="sticky top-0 z-30 flex items-center justify-between border-b border-slate-200 bg-white px-4 py-3 lg:hidden">
        <div className="flex items-center gap-2.5">
          <Logo size={26} />
          <span className="text-sm font-semibold">Knowledge Assistant</span>
        </div>
        <button type="button" onClick={() => setMenuOpen(true)} className="rounded-lg p-2 text-slate-600 hover:bg-slate-100" aria-label="Open menu">
          <MenuIcon />
        </button>
      </header>
      {menuOpen && (
        <div className="fixed inset-0 z-40 lg:hidden" role="dialog" aria-modal="true" aria-label="Menu">
          <div className="absolute inset-0 bg-slate-900/40" onClick={() => setMenuOpen(false)} />
          <div className="absolute inset-y-0 left-0 w-72 max-w-[85%] bg-white shadow-xl">
            <button type="button" onClick={() => setMenuOpen(false)} className="absolute right-3 top-4 rounded-lg p-2 text-slate-500 hover:bg-slate-100" aria-label="Close menu">
              <CloseIcon />
            </button>
            <Sidebar onNavigate={() => setMenuOpen(false)} />
          </div>
        </div>
      )}

      <main id="main" className="min-w-0 flex-1">
        <div className="mx-auto max-w-5xl px-4 py-8 sm:px-6 lg:px-10 lg:py-10">
          <Outlet />
        </div>
      </main>
    </div>
  )
}
