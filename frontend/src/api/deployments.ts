import apiClient from './client'
import type { DeploymentRecord, Page } from '../types'

export interface ListDeploymentsParams {
  applicationId?: string
  syncStatus?: string
  healthStatus?: string
  environment?: string
  page?: number
  size?: number
  sort?: string
}

export async function listDeployments(params: ListDeploymentsParams, signal?: AbortSignal): Promise<Page<DeploymentRecord>> {
  const response = await apiClient.get<Page<DeploymentRecord>>('/deployments', { params, signal })
  return response.data
}

export async function getApplicationDeployments(
  applicationId: string,
  page = 0,
  size = 10,
  signal?: AbortSignal,
): Promise<Page<DeploymentRecord>> {
  const response = await apiClient.get<Page<DeploymentRecord>>(
    `/applications/${applicationId}/deployments`,
    { params: { page, size, sort: 'deployedAt,desc' }, signal },
  )
  return response.data
}
