
import { useCallback, useEffect, useState } from 'react'
import PageHeader from '../components/PageHeader'
import UserFormModal from './UserFormModal'
import { listUsers, updateUser, deleteUser } from '../api/users'
import { extractApiError } from '../api/client'
import { useAuth } from '../context/useAuth'
import { useRequest } from '../hooks/useRequest'
import type { ManagedUser, Role } from '../types'

const ROLES: Role[] = [
  'ADMIN',
  'SECURITY_ENGINEER',
  'DEVELOPER',
  'RELEASE_MANAGER',
  'AUDITOR',
]

export default function Administration() {
  const { user: currentUser, hasRole } = useAuth()
  const isAdmin = hasRole('ADMIN')

  const [users, setUsers] = useState<ManagedUser[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [success, setSuccess] = useState<string | null>(null)
  const [modalOpen, setModalOpen] = useState(false)
  const [selectedUser, setSelectedUser] = useState<ManagedUser | null>(null)
  const [actionInProgress, setActionInProgress] = useState<string | null>(null)

  const loadUsers = useCallback((signal: AbortSignal) => listUsers(signal), [])

  const { run } = useRequest()

  useEffect(() => {
    run(
      signal => loadUsers(signal),
      data   => { setLoading(false); setError(null); setUsers(data) },
      err    => { setLoading(false); setError(extractApiError(err as Parameters<typeof extractApiError>[0]).message || 'Unable to load users.') },
    )
  }, [run, loadUsers])

  const refresh = () => {
    setLoading(true); setError(null)
    run(
      signal => loadUsers(signal),
      data   => { setLoading(false); setUsers(data) },
      err    => { setLoading(false); setError(extractApiError(err as Parameters<typeof extractApiError>[0]).message || 'Unable to load users.') },
    )
  }

  const openCreateModal = () => {
    setSelectedUser(null)
    setModalOpen(true)
    setError(null)
    setSuccess(null)
  }

  const openEditModal = (user: ManagedUser) => {
    setSelectedUser(user)
    setModalOpen(true)
    setError(null)
    setSuccess(null)
  }

  const handleSaved = async () => {
    setModalOpen(false)
    setSelectedUser(null)
    setSuccess('User saved successfully.')
    refresh()
  }

  const handleToggleStatus = async (target: ManagedUser) => {
    if (!isAdmin || actionInProgress) return

    if (target.id === currentUser?.id && target.enabled) {
      setError('You cannot disable your own account.')
      return
    }

    const action = target.enabled ? 'disable' : 'enable'

    if (!window.confirm(`Are you sure you want to ${action} ${target.username}?`)) {
      return
    }

    setActionInProgress(target.id)
    setError(null)
    setSuccess(null)

    try {
      await updateUser(target.id, { enabled: !target.enabled })
      setSuccess(`User ${target.username} ${action}d successfully.`)
      refresh()
    } catch (err) {
      setError(
        extractApiError(err as Parameters<typeof extractApiError>[0]).message ||
          `Unable to ${action} user.`,
      )
    } finally {
      setActionInProgress(null)
    }
  }

  const handleDelete = async (target: ManagedUser) => {
    if (!isAdmin || actionInProgress) return

    if (target.id === currentUser?.id) {
      setError('You cannot delete your own account.')
      return
    }

    if (!window.confirm(
      `Delete user "${target.username}" permanently? This action cannot be undone.`,
    )) {
      return
    }

    setActionInProgress(target.id)
    setError(null)
    setSuccess(null)

    try {
      await deleteUser(target.id)
      setSuccess(`User ${target.username} deleted successfully.`)
      refresh()
    } catch (err) {
      setError(
        extractApiError(err as Parameters<typeof extractApiError>[0]).message ||
          'Unable to delete user.',
      )
    } finally {
      setActionInProgress(null)
    }
  }

  const roleCounts = ROLES.map((role) => ({
    name: role,
    count: users.filter((u) => u.roles.includes(role)).length,
  }))

  return (
    <div>
      <PageHeader
        title="Administration"
        subtitle="User management, role assignment and system configuration"
        actions={
          isAdmin ? (
            <button
              type="button"
              className="btn-primary text-sm"
              onClick={openCreateModal}
            >
              + Create User
            </button>
          ) : undefined
        }
      />

      {error && (
        <div
          role="alert"
          className="mb-4 rounded-lg border border-red-500/30 bg-red-500/10 p-3 text-sm text-red-400"
        >
          {error}
        </div>
      )}

      {success && (
        <div
          role="status"
          className="mb-4 rounded-lg border border-green-500/30 bg-green-500/10 p-3 text-sm text-green-400"
        >
          {success}
        </div>
      )}

      {/* Role summary */}
      <div className="grid grid-cols-2 sm:grid-cols-5 gap-3 mb-6">
        {roleCounts.map((role) => (
          <div key={role.name} className="card p-4 text-center">
            <span className="text-xs font-medium text-accent-400">
              {role.name.replace(/_/g, ' ')}
            </span>
            <p className="text-lg font-semibold text-sentinel-100 mt-1">
              {loading ? '—' : role.count}
            </p>
          </div>
        ))}
      </div>

      {/* User list */}
      <div className="card overflow-hidden">
        <div className="flex items-center justify-between px-4 py-3 border-b border-sentinel-800">
          <div>
            <h3 className="text-sm font-semibold text-sentinel-100">
              User Accounts
            </h3>
            <p className="text-xs text-sentinel-500 mt-1">
              {loading ? 'Loading users...' : `${users.length} user(s)`}
            </p>
          </div>

          <button
            type="button"
            className="btn-secondary text-sm"
            onClick={() => refresh()}
            disabled={loading}          >
            Refresh
          </button>
        </div>

        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-sentinel-850 border-b border-sentinel-800">
              <tr className="text-left text-sentinel-400">
                <th className="px-4 py-3 font-medium">Username</th>
                <th className="px-4 py-3 font-medium">Display Name</th>
                <th className="px-4 py-3 font-medium">Email</th>
                <th className="px-4 py-3 font-medium">Roles</th>
                <th className="px-4 py-3 font-medium">Status</th>
                {isAdmin && (
                  <th className="px-4 py-3 font-medium">Actions</th>
                )}
              </tr>
            </thead>

            <tbody className="divide-y divide-sentinel-800">
              {loading ? (
                <tr>
                  <td
                    colSpan={isAdmin ? 6 : 5}
                    className="px-4 py-12 text-center text-sentinel-500"
                  >
                    Loading users...
                  </td>
                </tr>
              ) : users.length === 0 ? (
                <tr>
                  <td
                    colSpan={isAdmin ? 6 : 5}
                    className="px-4 py-12 text-center text-sentinel-500"
                  >
                    No users found.
                  </td>
                </tr>
              ) : (
                users.map((managedUser) => (
                  <tr
                    key={managedUser.id}
                    className="hover:bg-sentinel-850/50"
                  >
                    <td className="px-4 py-3 text-sentinel-100 font-medium">
                      {managedUser.username}
                      {managedUser.id === currentUser?.id && (
                        <span className="ml-2 text-xs text-accent-400">
                          You
                        </span>
                      )}
                    </td>

                    <td className="px-4 py-3 text-sentinel-300">
                      {managedUser.displayName || '—'}
                    </td>

                    <td className="px-4 py-3 text-sentinel-300">
                      {managedUser.email}
                    </td>

                    <td className="px-4 py-3">
                      <div className="flex flex-wrap gap-1">
                        {managedUser.roles.map((role) => (
                          <span
                            key={role}
                            className="rounded px-2 py-1 text-xs bg-sentinel-800 text-sentinel-300"
                          >
                            {role.replace(/_/g, ' ')}
                          </span>
                        ))}
                      </div>
                    </td>

                    <td className="px-4 py-3">
                      <span
                        className={`inline-flex rounded-full px-2 py-1 text-xs ${
                          managedUser.enabled
                            ? 'bg-green-500/10 text-green-400'
                            : 'bg-red-500/10 text-red-400'
                        }`}
                      >
                        {managedUser.enabled ? 'Active' : 'Disabled'}
                      </span>
                    </td>

                    {isAdmin && (
                      <td className="px-4 py-3">
                        <div className="flex flex-wrap gap-2">
                          <button
                            type="button"
                            className="text-accent-400 hover:text-accent-300 text-xs"
                            onClick={() => openEditModal(managedUser)}
                            disabled={actionInProgress !== null}
                          >
                            Edit
                          </button>

                          <button
                            type="button"
                            className="text-yellow-400 hover:text-yellow-300 text-xs"
                            onClick={() => void handleToggleStatus(managedUser)}
                            disabled={
                              actionInProgress !== null ||
                              (managedUser.id === currentUser?.id &&
                                managedUser.enabled)
                            }
                          >
                            {actionInProgress === managedUser.id
                              ? 'Working...'
                              : managedUser.enabled
                                ? 'Disable'
                                : 'Enable'}
                          </button>

                          <button
                            type="button"
                            className="text-red-400 hover:text-red-300 text-xs"
                            onClick={() => void handleDelete(managedUser)}
                            disabled={
                              actionInProgress !== null ||
                              managedUser.id === currentUser?.id
                            }
                          >
                            Delete
                          </button>
                        </div>
                      </td>
                    )}
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </div>

      <UserFormModal
        key={modalOpen ? (selectedUser ? `edit-${selectedUser.id}` : 'create') : 'closed'}
        open={modalOpen}
        onClose={() => setModalOpen(false)}
        onSaved={() => void handleSaved()}
        user={selectedUser}
      />
    </div>
  )
}
