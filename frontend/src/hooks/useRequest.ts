import { useRef, useCallback, useEffect } from 'react'
import axios from 'axios'

/**
 * Provides a stable `run` function that:
 *  - Creates a fresh AbortController for each invocation.
 *  - Aborts any previous in-flight request before starting a new one.
 *  - Tracks a monotonic generation counter so a stale response can never
 *    overwrite the result of a newer request, even if network ordering
 *    happens to deliver the older response last.
 *
 * On component unmount (and on React StrictMode cleanup cycles):
 *  - The active AbortController is aborted.
 *  - The generation counter is incremented.
 *  - The controller reference is cleared.
 * This ensures that in-flight requests are cancelled at the network layer
 * and that any pending callbacks cannot apply state to an unmounted component.
 *
 * Usage inside a useEffect:
 *
 *   const { run } = useRequest()
 *
 *   useEffect(() => {
 *     run(
 *       signal => fetchData(signal),
 *       result => { setLoading(false); setData(result) },
 *       err    => { setLoading(false); setError(err.message) },
 *     )
 *   }, [run, fetchData])
 *
 * Usage from an event handler (e.g. manual refresh):
 *
 *   const refresh = () => {
 *     setLoading(true)
 *     run(signal => fetchData(signal), ...)
 *   }
 *
 * The AbortController signal is passed to the API call so the HTTP request
 * is actually cancelled at the network layer (Axios ≥ 0.22.0 supports this).
 * Aborted requests throw an AxiosError with code ERR_CANCELED / name
 * CanceledError; those errors are silently swallowed by this hook and never
 * reach the onError callback.
 *
 * React StrictMode double-invokes effects (mount → cleanup → mount). The
 * cleanup aborts the first request and bumps the generation, so the first
 * response is always discarded. The second effect setup calls run() again,
 * starting a fresh request. No manual coordination is needed in callers.
 */
export function useRequest() {
  const generationRef = useRef(0)
  const controllerRef = useRef<AbortController | null>(null)

  // Stable cleanup function that reads the live ref values when it executes,
  // not when the effect mounts. The refs themselves are stable (never change),
  // so useCallback's dep list is empty and exhaustive-deps is satisfied.
  const cleanup = useCallback(() => {
    generationRef.current++
    controllerRef.current?.abort()
    controllerRef.current = null
  }, [generationRef, controllerRef])

  // Abort and invalidate when the component unmounts or when React StrictMode
  // triggers a cleanup cycle. The generation bump ensures that any callbacks
  // already in flight from a previous run() call cannot apply state.
  useEffect(() => {
    return cleanup
  }, [cleanup])

  const run = useCallback(<T>(
    fetcher: (signal: AbortSignal) => Promise<T>,
    onSuccess: (result: T) => void,
    onError: (err: Error) => void,
  ): void => {
    // Abort any previous in-flight request before starting a new one.
    controllerRef.current?.abort()

    const controller = new AbortController()
    controllerRef.current = controller

    // Every call gets a new generation stamp.
    const gen = ++generationRef.current

    fetcher(controller.signal).then(
      result => {
        // Discard if a newer request or unmount has superseded this one.
        if (gen !== generationRef.current) return
        onSuccess(result)
      },
      err => {
        // ERR_CANCELED / CanceledError is Axios's representation of an
        // AbortController abort in Axios ≥ 1.0. axios.isCancel() also covers
        // the legacy CancelToken path. Both are treated as silent.
        if (axios.isCancel(err) || err?.code === 'ERR_CANCELED' || err?.name === 'CanceledError' || err?.name === 'AbortError') return
        // Discard if unmount or a newer request superseded this one.
        if (gen !== generationRef.current) return
        onError(err instanceof Error ? err : new Error(String(err)))
      },
    )
  }, [])

  return { run }
}
