import { Link } from 'react-router'
import { Logo } from '../components/icons'

export function NotFoundPage() {
  return (
    <main className="flex min-h-dvh flex-col items-center justify-center px-4 text-center">
      <Logo size={40} />
      <h1 className="mt-5 text-2xl font-semibold tracking-tight text-slate-900">Page not found</h1>
      <p className="mt-2 text-sm text-slate-600">The page you're looking for doesn't exist.</p>
      <Link to="/" className="mt-6 text-sm font-medium text-indigo-600 hover:text-indigo-500">Go to the dashboard</Link>
    </main>
  )
}
