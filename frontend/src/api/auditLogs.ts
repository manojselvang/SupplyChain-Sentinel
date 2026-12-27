
import apiClient from './client'
import type { AuditEvent, Page } from '../types'

export interface ListAuditLogsParams {
  page?: number
  size?: number
  sort?: string
}

export async function listAuditLogs(
  params: ListAuditLogsParams,
  signal?: AbortSignal,
): Promise<Page<AuditEvent>> {
  const response = await apiClient.get<Page<AuditEvent>>(
    '/audit-logs',
    { params, signal },
  )
  return response.data
}
