
import { useState, useEffect, useCallback } from 'react'
import { Navigate } from 'react-router-dom'
import PageHeader from '../components/PageHeader'
import Pagination from '../components/Pagination'
import { listAuditLogs } from '../api/auditLogs'
import { extractApiError } from '../api/client'
import { useRequest } from '../hooks/useRequest'
import { useAuth } from '../context/useAuth'
import type { AuditEvent, Page } from '../types'

function escapeCsv(value: string): string {
  return `"${value.replace(/"/g, '""')}"`
}

function exportCsv(events: AuditEvent[]) {
  const headers = [
    'Timestamp', 'Actor ID', 'Actor Role', 'Action',
    'Entity Type', 'Entity ID', 'Details',
  ]

  const rows = events.map(event => [
    event.occurredAt,
    event.actorId ?? '',
    event.actorRole ?? '',
    event.action,
    event.entityType ?? '',
    event.entityId ?? '',
    event.eventDetails ?? '',
  ])

  const csv = [headers, ...rows]
    .map(row => row.map(value => escapeCsv(String(value))).join(','))
    .join('\r\n')

  const blob = new Blob([`\uFEFF${csv}`], {
    type: 'text/csv;charset=utf-8;',
  })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `supplychain-sentinel-audit-logs-${new Date().toISOString().slice(0, 10)}.csv`
  link.click()
  URL.revokeObjectURL(url)
}

function formatDetails(details: string | null): string {
  if (!details) return '—'
  try {
    return JSON.stringify(JSON.parse(details), null, 2)
  } catch {
    return details
  }
}

export default function AuditLogs() {
  const { hasRole } = useAuth()

  const [data, setData] = useState<Page<AuditEvent> | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [page, setPage] = useState(0)

  const pageSize = 20
  const { run } = useRequest()

  const fetchData = useCallback(
    (signal: AbortSignal) =>
      listAuditLogs({
        page,
        size: pageSize,
        sort: 'occurredAt,desc',
      }, signal),
    [page],
  )

  useEffect(() => {
    setLoading(true)
    run(
      signal => fetchData(signal),
      result => {
        setData(result)
        setError(null)
        setLoading(false)
      },
      err => {
        setError(
          extractApiError(err as Parameters<typeof extractApiError>[0]).message,
        )
        setLoading(false)
      },
    )
  }, [run, fetchData])

  const refresh = () => {
    setLoading(true)
    run(
      signal => fetchData(signal),
      result => {
        setData(result)
        setError(null)
        setLoading(false)
      },
      err => {
        setError(
          extractApiError(err as Parameters<typeof extractApiError>[0]).message,
        )
        setLoading(false)
      },
    )
  }

  if (!hasRole('ADMIN')) {
    return <Navigate to="/" replace />
  }

  return (
    <div>
      <PageHeader
        title="Audit Logs"
        subtitle="Append-only audit trail of platform actions and events"
        actions={
          <div className="flex gap-2">
            <button
              onClick={refresh}
              className="btn-secondary text-sm"
              disabled={loading}
            >
              Refresh
            </button>
            <button
              onClick={() => data && exportCsv(data.content)}
              className="btn-secondary text-sm"
              disabled={!data || data.content.length === 0}
            >
              Export CSV
            </button>
          </div>
        }
      />

      {error && (
        <div className="card p-4 mb-4 bg-red-500/10 border-red-500/30">
          <p className="text-sm text-red-400">{error}</p>
        </div>
      )}

      <div className="card overflow-hidden">
        {loading ? (
          <div className="flex items-center justify-center py-16">
            <div className="w-8 h-8 border-2 border-accent-500 border-t-transparent rounded-full animate-spin" />
          </div>
        ) : !data || data.content.length === 0 ? (
          <div className="px-4 py-16 text-center text-sentinel-500">
            No audit events have been recorded yet.
          </div>
        ) : (
          <>
            <div className="overflow-x-auto">
              <table className="w-full text-sm">
                <thead className="bg-sentinel-850 border-b border-sentinel-800">
                  <tr className="text-left text-sentinel-400">
                    <th className="px-4 py-3 font-medium">Timestamp</th>
                    <th className="px-4 py-3 font-medium">Actor</th>
                    <th className="px-4 py-3 font-medium">Action</th>
                    <th className="px-4 py-3 font-medium">Entity</th>
                    <th className="px-4 py-3 font-medium">Details</th>
                  </tr>
                </thead>
                <tbody>
                  {data.content.map(event => (
                    <tr
                      key={event.id}
                      className="border-b border-sentinel-800/50 hover:bg-sentinel-850/50"
                    >
                      <td className="px-4 py-3 text-sentinel-400 text-xs whitespace-nowrap">
                        {new Date(event.occurredAt).toLocaleString()}
                      </td>
                      <td className="px-4 py-3">
                        <div className="text-sentinel-200">
                          {event.actorRole ?? 'Unknown'}
                        </div>
                        <div className="text-sentinel-500 text-xs font-mono">
                          {event.actorId ?? 'System'}
                        </div>
                      </td>
                      <td className="px-4 py-3 text-sentinel-200 font-medium">
                        {event.action}
                      </td>
                      <td className="px-4 py-3">
                        <div className="text-sentinel-300">
                          {event.entityType ?? '—'}
                        </div>
                        <div className="text-sentinel-500 text-xs font-mono">
                          {event.entityId ?? ''}
                        </div>
                      </td>
                      <td className="px-4 py-3 text-sentinel-400 text-xs max-w-sm">
                        <pre className="whitespace-pre-wrap break-words">
                          {formatDetails(event.eventDetails)}
                        </pre>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            <Pagination
              page={data.number}
              size={data.size}
              totalElements={data.totalElements}
              totalPages={data.totalPages}
              onPageChange={setPage}
            />
          </>
        )}
      </div>
    </div>
  )
}
