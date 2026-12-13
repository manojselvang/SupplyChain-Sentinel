
import { useState, type FormEvent } from 'react'
import Modal from '../components/Modal'
import { extractApiError } from '../api/client'
import { createUser, updateUser } from '../api/users'
import type { ManagedUser, Role } from '../types'

interface Props {
  open: boolean
  onClose: () => void
  onSaved: () => void
  user?: ManagedUser | null
}

const ROLES: Role[] = [
  'ADMIN',
  'SECURITY_ENGINEER',
  'DEVELOPER',
  'RELEASE_MANAGER',
  'AUDITOR',
]

// UserFormModal is mounted with a unique `key` by Administration.tsx so it
// re-mounts fresh on each open. Lazy initial state eliminates the prop-sync
// effect and ensures stale form values are never carried between sessions.
export default function UserFormModal({
  open,
  onClose,
  onSaved,
  user,
}: Props) {
  const isEdit = Boolean(user)
  const [username, setUsername] = useState(() => user?.username ?? '')
  const [email, setEmail] = useState(() => user?.email ?? '')
  const [displayName, setDisplayName] = useState(() => user?.displayName ?? '')
  const [password, setPassword] = useState('')
  const [roles, setRoles] = useState<Role[]>(() => user?.roles ?? ['DEVELOPER'])
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const toggleRole = (role: Role) => {
    setRoles((current) =>
      current.includes(role)
        ? current.filter((r) => r !== role)
        : [...current, role],
    )
  }

  const handleSubmit = async (event: FormEvent) => {
    event.preventDefault()
    if (loading) return

    setError(null)

    if (roles.length === 0) {
      setError('Select at least one role.')
      return
    }

    if (!isEdit && password.length < 8) {
      setError('Password must contain at least 8 characters.')
      return
    }

    if (isEdit && password && password.length < 8) {
      setError('New password must contain at least 8 characters.')
      return
    }

    setLoading(true)

    try {
      if (user) {
        await updateUser(user.id, {
          email: email.trim(),
          displayName: displayName.trim(),
          roles,
          ...(password ? { password } : {}),
        })
      } else {
        await createUser({
          username: username.trim(),
          email: email.trim(),
          displayName: displayName.trim(),
          password,
          roles,
        })
      }

      onSaved()
      onClose()
    } catch (err) {
      setError(
        extractApiError(
          err as Parameters<typeof extractApiError>[0],
        ).message || 'Unable to save user.',
      )
    } finally {
      setLoading(false)
    }
  }

  return (
    <Modal
      open={open}
      onClose={() => { if (!loading) onClose() }}
      title={isEdit ? 'Edit User' : 'Create User'}
    >
      <form onSubmit={handleSubmit} className="space-y-4">
        {error && (
          <div role="alert" className="rounded-lg border border-red-500/30 bg-red-500/10 p-3 text-sm text-red-400">
            {error}
          </div>
        )}

        <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
          <div>
            <label htmlFor="user-username" className="block text-sm text-sentinel-300 mb-1.5">
              Username
            </label>
            <input
              id="user-username"
              className="input-field"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              required
              maxLength={100}
              disabled={isEdit || loading}
              autoComplete="off"
            />
          </div>

          <div>
            <label htmlFor="user-email" className="block text-sm text-sentinel-300 mb-1.5">
              Email
            </label>
            <input
              id="user-email"
              className="input-field"
              type="email"
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              required
              disabled={loading}
            />
          </div>
        </div>

        <div>
          <label htmlFor="user-display-name" className="block text-sm text-sentinel-300 mb-1.5">
            Display Name
          </label>
          <input
            id="user-display-name"
            className="input-field"
            value={displayName}
            onChange={(e) => setDisplayName(e.target.value)}
            disabled={loading}
          />
        </div>

        <div>
          <label htmlFor="user-password" className="block text-sm text-sentinel-300 mb-1.5">
            {isEdit ? 'New Password (optional)' : 'Password'}
          </label>
          <input
            id="user-password"
            className="input-field"
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            minLength={8}
            maxLength={255}
            required={!isEdit}
            disabled={loading}
            autoComplete="new-password"
          />
          <p className="text-xs text-sentinel-500 mt-1">
            {isEdit
              ? 'Leave blank to keep the existing password.'
              : 'Minimum 8 characters. Use a strong, unique password.'}
          </p>
        </div>

        <fieldset disabled={loading}>
          <legend className="block text-sm text-sentinel-300 mb-2">
            Roles
          </legend>
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
            {ROLES.map((role) => (
              <label key={role} className="flex items-center gap-2 text-sm text-sentinel-200">
                <input
                  type="checkbox"
                  checked={roles.includes(role)}
                  onChange={() => toggleRole(role)}
                  className="accent-accent-500"
                />
                {role.replace(/_/g, ' ')}
              </label>
            ))}
          </div>
        </fieldset>

        <div className="flex justify-end gap-2 border-t border-sentinel-800 pt-4">
          <button
            type="button"
            className="btn-secondary text-sm"
            onClick={onClose}
            disabled={loading}
          >
            Cancel
          </button>
          <button
            type="submit"
            className="btn-primary text-sm"
            disabled={loading}
          >
            {loading ? 'Saving...' : isEdit ? 'Update User' : 'Create User'}
          </button>
        </div>
      </form>
    </Modal>
  )
}
