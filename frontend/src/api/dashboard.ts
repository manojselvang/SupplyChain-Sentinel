import apiClient from './client'
import type { DashboardSummary } from '../types'

export async function getDashboardSummary(signal?: AbortSignal): Promise<DashboardSummary> {
  const response = await apiClient.get<DashboardSummary>('/dashboard/summary', { signal })
  return response.data
}
