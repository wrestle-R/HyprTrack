import * as React from "react"

export function useDesktopQuery<T>(
  loader: () => Promise<T>,
  dependencies: React.DependencyList,
  scopeKey: string
) {
  const [state, setState] = React.useState<{
    data: T | null
    error: string | null
    updatedAt: Date | null
    loading: boolean
    refreshing: boolean
    scopeKey: string
  }>({
    data: null,
    error: null,
    updatedAt: null,
    loading: true,
    refreshing: false,
    scopeKey,
  })

  // The desktop serializes reads. Wait here so superseded requests can
  // drop out before they enter the shared database queue.
  const inFlight = React.useRef<Promise<void> | null>(null)

  React.useEffect(() => {
    let cancelled = false

    setState((current) => {
      // The initial render already shows the loading state. A second
      // request for the same scope can also reuse its pending indicator.
      if (current.scopeKey === scopeKey) {
        if (current.loading || current.refreshing) return current
        if (current.data !== null) {
          return { ...current, error: null, loading: false, refreshing: true }
        }
      }
      return {
        data: null,
        error: null,
        updatedAt: null,
        loading: true,
        refreshing: false,
        scopeKey,
      }
    })

    async function load() {
      try {
        const data = await loader()
        if (cancelled) {
          return
        }
        setState({
          data,
          error: null,
          updatedAt: new Date(),
          loading: false,
          refreshing: false,
          scopeKey,
        })
      } catch (error: unknown) {
        if (cancelled) {
          return
        }
        setState((current) => ({
          ...current,
          error:
            error instanceof Error
              ? error.message
              : "The desktop data could not be loaded.",
          loading: false,
          refreshing: false,
        }))
      } finally {
        inFlight.current = null
      }
    }

    function start() {
      if (!cancelled) inFlight.current = load()
    }
    if (inFlight.current) void inFlight.current.then(start)
    else start()

    return () => {
      cancelled = true
    }
  }, dependencies)

  if (state.scopeKey !== scopeKey) {
    return {
      data: null,
      error: null,
      updatedAt: null,
      loading: true,
      refreshing: false,
    }
  }

  return {
    data: state.data,
    error: state.error,
    updatedAt: state.updatedAt,
    loading: state.loading,
    refreshing: state.refreshing,
  }
}
