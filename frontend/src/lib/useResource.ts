import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError } from '../api/client'

export interface Resource<T> {
  data: T | null
  error: string | null
  /** The backend's error code (e.g. INVALID_ASSISTANT_TOKEN) when the last load failed. */
  errorCode: string | null
  loading: boolean
  /** Fetch again. With `quiet`, keep showing the current data instead of a loading state. */
  reload: (quiet?: boolean) => Promise<void>
  setData: (data: T) => void
}

/** Loads one API resource, cancelling the request if the component goes away. */
export function useResource<T>(fetcher: (signal: AbortSignal) => Promise<T>): Resource<T> {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [errorCode, setErrorCode] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const fetcherRef = useRef(fetcher)
  fetcherRef.current = fetcher
  const controller = useRef<AbortController | null>(null)

  const reload = useCallback(async (quiet = false) => {
    controller.current?.abort()
    const current = new AbortController()
    controller.current = current
    if (!quiet) setLoading(true)
    try {
      const result = await fetcherRef.current(current.signal)
      if (current.signal.aborted) return
      setData(result)
      setError(null)
      setErrorCode(null)
    } catch (e) {
      if (current.signal.aborted) return
      setError(e instanceof ApiError ? e.message : 'Something went wrong. Please try again.')
      setErrorCode(e instanceof ApiError ? e.code : null)
    } finally {
      if (!current.signal.aborted) setLoading(false)
    }
  }, [])

  useEffect(() => {
    void reload()
    return () => controller.current?.abort()
  }, [reload])

  return { data, error, errorCode, loading, reload, setData }
}
