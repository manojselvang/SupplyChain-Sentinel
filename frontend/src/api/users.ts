
import apiClient from './client'
import type { ManagedUser, Role } from '../types'

export interface CreateUserRequest {
  username: string
  email: string
  password: string
  displayName?: string
  roles: Role[]
}

export interface UpdateUserRequest {
  email?: string
  displayName?: string
  roles?: Role[]
  enabled?: boolean
  password?: string
}

export async function listUsers(signal?: AbortSignal): Promise<ManagedUser[]> {
  const response = await apiClient.get<ManagedUser[]>('/users', { signal })
  return response.data
}

export async function createUser(
  data: CreateUserRequest,
): Promise<ManagedUser> {
  const response = await apiClient.post<ManagedUser>('/users', data)
  return response.data
}

export async function updateUser(
  id: string,
  data: UpdateUserRequest,
): Promise<ManagedUser> {
  const response = await apiClient.put<ManagedUser>(`/users/${id}`, data)
  return response.data
}

export async function deleteUser(id: string): Promise<void> {
  await apiClient.delete(`/users/${id}`)
}
