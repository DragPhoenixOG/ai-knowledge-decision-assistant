import type { ReactNode } from 'react'
import { Navigate, Route, Routes, useLocation } from 'react-router'
import { useAuth } from './auth/AuthContext'
import { DashboardLayout } from './layouts/DashboardLayout'
import { AssistantPage } from './pages/AssistantPage'
import { KnowledgeBasePage } from './pages/KnowledgeBasePage'
import { LoginPage } from './pages/LoginPage'
import { NotFoundPage } from './pages/NotFoundPage'
import { PublicAssistantPage } from './pages/PublicAssistantPage'
import { RegisterPage } from './pages/RegisterPage'
import { UsagePage } from './pages/UsagePage'

function RequireAuth({ children }: { children: ReactNode }) {
  const { session } = useAuth()
  const location = useLocation()
  if (!session) return <Navigate to="/login" replace state={{ from: location.pathname }} />
  return children
}

/** Login and register. Once signed in, this is the one place that moves the user on. */
function GuestOnly({ children }: { children: ReactNode }) {
  const { session } = useAuth()
  const from = (useLocation().state as { from?: string } | null)?.from
  return session ? <Navigate to={from ?? '/dashboard'} replace /> : children
}

export function App() {
  return (
    <Routes>
      <Route path="/" element={<Navigate to="/dashboard" replace />} />
      <Route path="/login" element={<GuestOnly><LoginPage /></GuestOnly>} />
      <Route path="/register" element={<GuestOnly><RegisterPage /></GuestOnly>} />
      <Route path="/dashboard" element={<RequireAuth><DashboardLayout /></RequireAuth>}>
        <Route index element={<Navigate to="knowledge-base" replace />} />
        <Route path="knowledge-base" element={<KnowledgeBasePage />} />
        <Route path="assistant" element={<AssistantPage />} />
        <Route path="usage" element={<UsagePage />} />
      </Route>
      {/* Public: the shareable, iframe-embeddable assistant page. */}
      <Route path="/assistant/:token" element={<PublicAssistantPage />} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  )
}
