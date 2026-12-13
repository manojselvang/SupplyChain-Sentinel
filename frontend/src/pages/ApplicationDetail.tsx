import { useState, useEffect, useCallback } from 'react'
import { useParams, useNavigate } from 'react-router-dom'
import PageHeader from '../components/PageHeader'
import ConfirmDialog from '../components/ConfirmDialog'
import ApplicationFormModal from './ApplicationFormModal'
import { getApplication, deleteApplication } from '../api/applications'
import { getApplicationPipelineRuns } from '../api/pipelineRuns'
import { getApplicationSecurityFindings } from '../api/securityFindings'
import { getApplicationSboms } from '../api/sboms'
import { getApplicationArtifactVerifications } from '../api/artifactVerifications'
import { getApplicationDeployments } from '../api/deployments'
import { extractApiError } from '../api/client'
import { useAuth } from '../context/useAuth'
import { useRequest } from '../hooks/useRequest'
import type { Application, PipelineRun, SecurityFinding, SbomDocument, ArtifactVerification, DeploymentRecord, Page } from '../types'

// ── Detail field component ─────────────────────────────────

function Field({ label, value }: { label: string; value: React.ReactNode }) {
  return (
    <div className="flex flex-col gap-0.5">
      <span className="text-xs text-sentinel-400 uppercase tracking-wide">{label}</span>
      <span className="text-sm text-sentinel-200">{value || '—'}</span>
    </div>
  )
}

function Badge({ value, type }: { value: string; type: 'criticality' | 'status' }) {
  const cls = type === 'criticality'
    ? value === 'CRITICAL' ? 'badge-critical'
      : value === 'HIGH' ? 'badge-high'
      : value === 'MEDIUM' ? 'badge-medium'
      : 'badge-low'
    : value === 'ACTIVE' ? 'bg-green-500/15 text-green-400 border border-green-500/30'
      : value === 'DEPRECATED' ? 'bg-amber-500/15 text-amber-400 border border-amber-500/30'
      : value === 'PLANNING' ? 'bg-blue-500/15 text-blue-400 border border-blue-500/30'
      : 'bg-sentinel-700/40 text-sentinel-400 border border-sentinel-600/50'
  return <span className={`badge ${cls}`}>{value}</span>
}

// ── Main component ──────────────────────────────────────────

export default function ApplicationDetail() {
  const { id } = useParams<{ id: string }>()
  const navigate = useNavigate()
  const { hasRole, hasAnyRole } = useAuth()

  const canEdit = hasAnyRole('ADMIN', 'SECURITY_ENGINEER')
  const canDelete = hasRole('ADMIN')

  const [app, setApp] = useState<Application | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [formOpen, setFormOpen] = useState(false)
  const [deleteOpen, setDeleteOpen] = useState(false)
  const [deleting, setDeleting] = useState(false)

  // Pipeline history state — starts loading; spinner shows on initial render
  const [pipelineRuns, setPipelineRuns] = useState<Page<PipelineRun> | null>(null)
  const [pipelineLoading, setPipelineLoading] = useState(true)

  // Security findings state — starts loading
  const [findings, setFindings] = useState<Page<SecurityFinding> | null>(null)
  const [findingsLoading, setFindingsLoading] = useState(true)

  // SBOM history state — starts loading
  const [sboms, setSboms] = useState<Page<SbomDocument> | null>(null)
  const [sbomsLoading, setSbomsLoading] = useState(true)

  // Artifact verification state — starts loading
  const [verifications, setVerifications] = useState<Page<ArtifactVerification> | null>(null)
  const [verificationsLoading, setVerificationsLoading] = useState(true)

  // Deployment state — starts loading
  const [deployments, setDeployments] = useState<Page<DeploymentRecord> | null>(null)
  const [deploymentsLoading, setDeploymentsLoading] = useState(true)

  const fetchApp = useCallback((signal: AbortSignal) => id ? getApplication(id, signal) : Promise.reject(new Error('No ID')), [id])
  const fetchPipelineRuns = useCallback((signal: AbortSignal) => id ? getApplicationPipelineRuns(id, 0, 10, signal) : Promise.reject(new Error('No ID')), [id])
  const fetchFindings = useCallback((signal: AbortSignal) => id ? getApplicationSecurityFindings(id, 0, 10, signal) : Promise.reject(new Error('No ID')), [id])
  const fetchSboms = useCallback((signal: AbortSignal) => id ? getApplicationSboms(id, 0, 5, signal) : Promise.reject(new Error('No ID')), [id])
  const fetchVerifications = useCallback((signal: AbortSignal) => id ? getApplicationArtifactVerifications(id, 0, 5, signal) : Promise.reject(new Error('No ID')), [id])
  const fetchDeployments = useCallback((signal: AbortSignal) => id ? getApplicationDeployments(id, 0, 5, signal) : Promise.reject(new Error('No ID')), [id])

  // Each section gets its own useRequest so their loading/data/error states
  // are independent and each request can be cancelled individually.
  const { run: runApp }           = useRequest()
  const { run: runPipelines }     = useRequest()
  const { run: runFindings }      = useRequest()
  const { run: runSboms }         = useRequest()
  const { run: runVerifications } = useRequest()
  const { run: runDeployments }   = useRequest()

  // All six requests fire in parallel. Because each has its own useRequest
  // instance, changing the id aborts all six previous requests simultaneously.
  useEffect(() => {
    if (!id) return

    runApp(
      signal => fetchApp(signal),
      result  => { setLoading(false); setError(null); setApp(result) },
      err     => { setLoading(false); setError(extractApiError(err as Parameters<typeof extractApiError>[0]).message) },
    )
    runPipelines(
      signal => fetchPipelineRuns(signal),
      result  => { setPipelineLoading(false); setPipelineRuns(result) },
      ()      => { setPipelineLoading(false); setPipelineRuns(null) },
    )
    runFindings(
      signal => fetchFindings(signal),
      result  => { setFindingsLoading(false); setFindings(result) },
      ()      => { setFindingsLoading(false); setFindings(null) },
    )
    runSboms(
      signal => fetchSboms(signal),
      result  => { setSbomsLoading(false); setSboms(result) },
      ()      => { setSbomsLoading(false); setSboms(null) },
    )
    runVerifications(
      signal => fetchVerifications(signal),
      result  => { setVerificationsLoading(false); setVerifications(result) },
      ()      => { setVerificationsLoading(false); setVerifications(null) },
    )
    runDeployments(
      signal => fetchDeployments(signal),
      result  => { setDeploymentsLoading(false); setDeployments(result) },
      ()      => { setDeploymentsLoading(false); setDeployments(null) },
    )
  }, [runApp, runPipelines, runFindings, runSboms, runVerifications, runDeployments,
      fetchApp, fetchPipelineRuns, fetchFindings, fetchSboms, fetchVerifications, fetchDeployments, id])

  const handleDelete = async () => {
    if (!app) return
    setDeleting(true)
    try {
      await deleteApplication(app.id)
      navigate('/applications')
    } catch (err) {
      setError(extractApiError(err as Parameters<typeof extractApiError>[0]).message)
      setDeleteOpen(false)
    } finally {
      setDeleting(false)
    }
  }

  if (loading) {
    return (
      <div className="flex items-center justify-center py-16">
        <div className="w-8 h-8 border-2 border-accent-500 border-t-transparent rounded-full animate-spin" />
      </div>
    )
  }

  if (error || !app) {
    return (
      <div>
        <PageHeader title="Application Details" />
        <div className="card p-6 text-center">
          <p className="text-sm text-red-400 mb-3">{error || 'Application not found'}</p>
          <button onClick={() => navigate('/applications')} className="btn-secondary text-sm">
            Back to Applications
          </button>
        </div>
      </div>
    )
  }

  return (
    <div>
      <PageHeader
        title={app.name}
        subtitle={`Application key: ${app.applicationKey}`}
        actions={
          <div className="flex items-center gap-2">
            <button onClick={() => navigate('/applications')} className="btn-secondary text-sm">
              ← Back
            </button>
            {canEdit && (
              <button onClick={() => setFormOpen(true)} className="btn-secondary text-sm">
                Edit
              </button>
            )}
            {canDelete && (
              <button
                onClick={() => setDeleteOpen(true)}
                className="text-sm px-4 py-2 rounded-lg font-medium text-white bg-red-600 hover:bg-red-700 transition-colors"
              >
                Delete
              </button>
            )}
          </div>
        }
      />

      {error && (
        <div className="card p-4 mb-4 bg-red-500/10 border-red-500/30">
          <p className="text-sm text-red-400">{error}</p>
        </div>
      )}

      {/* Key information */}
      <div className="card p-5 mb-4">
        <h3 className="text-sm font-medium text-sentinel-200 mb-4">Overview</h3>
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
          <Field label="Name" value={app.name} />
          <Field label="Application Key" value={<span className="font-mono text-xs">{app.applicationKey}</span>} />
          <Field label="Description" value={app.description} />
          <Field label="Business Unit" value={app.businessUnit} />
          <Field label="Business Owner" value={app.businessOwner} />
          <Field label="Technical Owner" value={app.technicalOwner} />
        </div>
      </div>

      {/* Security info */}
      <div className="card p-5 mb-4">
        <h3 className="text-sm font-medium text-sentinel-200 mb-4">Security &amp; Deployment</h3>
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
          <div className="flex flex-col gap-0.5">
            <span className="text-xs text-sentinel-400 uppercase tracking-wide">Criticality</span>
            <Badge value={app.criticality} type="criticality" />
          </div>
          <div className="flex flex-col gap-0.5">
            <span className="text-xs text-sentinel-400 uppercase tracking-wide">Lifecycle Status</span>
            <Badge value={app.lifecycleStatus} type="status" />
          </div>
          <Field label="Data Classification" value={app.dataClassification} />
          <Field label="Hosting Environment" value={app.hostingEnvironment.replace('_', ' ')} />
          <Field label="Internet Facing" value={app.internetFacing ? 'Yes' : 'No'} />
          <Field label="Primary Language" value={app.primaryLanguage} />
        </div>
      </div>

      {/* Repository and timestamps */}
      <div className="card p-5 mb-4">
        <h3 className="text-sm font-medium text-sentinel-200 mb-4">Links &amp; Metadata</h3>
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
          <Field
            label="Repository URL"
            value={app.repositoryUrl ? (
              <a href={app.repositoryUrl} target="_blank" rel="noopener noreferrer" className="text-accent-400 hover:underline">
                {app.repositoryUrl}
              </a>
            ) : null}
          />
          <Field label="Created At" value={app.createdAt ? new Date(app.createdAt).toLocaleString() : '—'} />
          <Field label="Updated At" value={app.updatedAt ? new Date(app.updatedAt).toLocaleString() : '—'} />
        </div>
      </div>

      {/* Pipeline history */}
      <div className="card overflow-hidden mb-4">
        <h3 className="text-sm font-medium text-sentinel-200 px-5 py-4 border-b border-sentinel-800">
          Pipeline History
        </h3>
        {pipelineLoading ? (
          <div className="flex items-center justify-center py-8">
            <div className="w-6 h-6 border-2 border-accent-500 border-t-transparent rounded-full animate-spin" />
          </div>
        ) : !pipelineRuns || pipelineRuns.content.length === 0 ? (
          <div className="px-5 py-8 text-center text-sentinel-500 text-sm">
            No pipeline runs yet for this application.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-sentinel-850 border-b border-sentinel-800">
                <tr className="text-left text-sentinel-400">
                  <th className="px-4 py-3 font-medium">Provider</th>
                  <th className="px-4 py-3 font-medium">Workflow</th>
                  <th className="px-4 py-3 font-medium">Branch</th>
                  <th className="px-4 py-3 font-medium">Commit</th>
                  <th className="px-4 py-3 font-medium">Status</th>
                  <th className="px-4 py-3 font-medium">Started</th>
                </tr>
              </thead>
              <tbody>
                {pipelineRuns.content.map((run) => {
                  const statusCls = run.status === 'SUCCESS'
                    ? 'bg-green-500/15 text-green-400 border border-green-500/30'
                    : run.status === 'FAILED'
                    ? 'bg-red-500/15 text-red-400 border border-red-500/30'
                    : run.status === 'RUNNING'
                    ? 'bg-blue-500/15 text-blue-400 border border-blue-500/30'
                    : 'bg-sentinel-700/40 text-sentinel-400 border border-sentinel-600/50'
                  return (
                    <tr key={run.id} className="border-b border-sentinel-800/50 hover:bg-sentinel-850/50 transition-colors">
                      <td className="px-4 py-3 text-sentinel-400 text-xs">{run.provider.replace('_', ' ')}</td>
                      <td className="px-4 py-3 text-sentinel-300">{run.workflowName || '—'}</td>
                      <td className="px-4 py-3 text-sentinel-400 font-mono text-xs">{run.branchName || '—'}</td>
                      <td className="px-4 py-3 text-sentinel-400 font-mono text-xs">{run.commitSha ? run.commitSha.substring(0, 8) : '—'}</td>
                      <td className="px-4 py-3"><span className={`badge ${statusCls}`}>{run.status}</span></td>
                      <td className="px-4 py-3 text-sentinel-400 text-xs">{run.startedAt ? new Date(run.startedAt).toLocaleString() : '—'}</td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {/* Security findings */}
      <div className="card overflow-hidden mb-4">
        <h3 className="text-sm font-medium text-sentinel-200 px-5 py-4 border-b border-sentinel-800">
          Security Findings
        </h3>
        {findingsLoading ? (
          <div className="flex items-center justify-center py-8">
            <div className="w-6 h-6 border-2 border-accent-500 border-t-transparent rounded-full animate-spin" />
          </div>
        ) : !findings || findings.content.length === 0 ? (
          <div className="px-5 py-8 text-center text-sentinel-500 text-sm">
            No security findings for this application.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-sentinel-850 border-b border-sentinel-800">
                <tr className="text-left text-sentinel-400">
                  <th className="px-4 py-3 font-medium">Title</th>
                  <th className="px-4 py-3 font-medium">CVE / Rule</th>
                  <th className="px-4 py-3 font-medium">Severity</th>
                  <th className="px-4 py-3 font-medium">Scanner</th>
                  <th className="px-4 py-3 font-medium">Package</th>
                  <th className="px-4 py-3 font-medium">Status</th>
                  <th className="px-4 py-3 font-medium">Last Seen</th>
                </tr>
              </thead>
              <tbody>
                {findings.content.map((f) => {
                  const sevCls = f.severity === 'CRITICAL' ? 'badge-critical'
                    : f.severity === 'HIGH' ? 'badge-high'
                    : f.severity === 'MEDIUM' ? 'badge-medium'
                    : f.severity === 'LOW' ? 'badge-low' : 'badge-info'
                  const statCls = f.status === 'OPEN' ? 'bg-red-500/15 text-red-400 border border-red-500/30'
                    : f.status === 'ACKNOWLEDGED' ? 'bg-amber-500/15 text-amber-400 border border-amber-500/30'
                    : f.status === 'REMEDIATED' ? 'bg-green-500/15 text-green-400 border border-green-500/30'
                    : 'bg-blue-500/15 text-blue-400 border border-blue-500/30'
                  return (
                    <tr key={f.id} className="border-b border-sentinel-800/50 hover:bg-sentinel-850/50 transition-colors">
                      <td className="px-4 py-3 text-sentinel-200">{f.title}</td>
                      <td className="px-4 py-3 text-sentinel-400 font-mono text-xs">{f.vulnerabilityId || f.ruleId || '—'}</td>
                      <td className="px-4 py-3"><span className={`badge ${sevCls}`}>{f.severity}</span></td>
                      <td className="px-4 py-3 text-sentinel-400 text-xs">{f.scanner}</td>
                      <td className="px-4 py-3 text-sentinel-400">{f.affectedPackage || '—'}</td>
                      <td className="px-4 py-3"><span className={`badge ${statCls}`}>{f.status}</span></td>
                      <td className="px-4 py-3 text-sentinel-400 text-xs">{f.lastSeen ? new Date(f.lastSeen).toLocaleString() : '—'}</td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {/* SBOM history */}
      <div className="card overflow-hidden mb-4">
        <h3 className="text-sm font-medium text-sentinel-200 px-5 py-4 border-b border-sentinel-800">
          SBOM Documents
        </h3>
        {sbomsLoading ? (
          <div className="flex items-center justify-center py-8"><div className="w-6 h-6 border-2 border-accent-500 border-t-transparent rounded-full animate-spin" /></div>
        ) : !sboms || sboms.content.length === 0 ? (
          <div className="px-5 py-8 text-center text-sentinel-500 text-sm">No SBOM documents yet.</div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-sentinel-850 border-b border-sentinel-800">
                <tr className="text-left text-sentinel-400">
                  <th className="px-4 py-3 font-medium">Version</th>
                  <th className="px-4 py-3 font-medium">Components</th>
                  <th className="px-4 py-3 font-medium">Artifact Digest</th>
                  <th className="px-4 py-3 font-medium">Ingested</th>
                </tr>
              </thead>
              <tbody>
                {sboms.content.map(s => (
                  <tr key={s.id} className="border-b border-sentinel-800/50 hover:bg-sentinel-850/50">
                    <td className="px-4 py-3"><span className="badge badge-info">{s.specVersion || '—'}</span></td>
                    <td className="px-4 py-3 text-accent-400 font-semibold">{s.componentCount}</td>
                    <td className="px-4 py-3 text-sentinel-400 font-mono text-xs">{s.artifactDigest ? s.artifactDigest.substring(0, 12) + '…' : '—'}</td>
                    <td className="px-4 py-3 text-sentinel-400 text-xs">{new Date(s.ingestedAt).toLocaleString()}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {/* Artifact verification history */}
      <div className="card overflow-hidden mb-4">
        <div className="px-5 py-4 border-b border-sentinel-800">
          <h3 className="text-sm font-medium text-sentinel-200">Artifact Integrity</h3>
          <p className="text-xs text-sentinel-500 mt-0.5">CI-reported Cosign verification results</p>
        </div>
        {verificationsLoading ? (
          <div className="flex items-center justify-center py-8"><div className="w-6 h-6 border-2 border-accent-500 border-t-transparent rounded-full animate-spin" /></div>
        ) : !verifications || verifications.content.length === 0 ? (
          <div className="px-5 py-8 text-center text-sentinel-500 text-sm">No verification records yet.</div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-sentinel-850 border-b border-sentinel-800">
                <tr className="text-left text-sentinel-400">
                  <th className="px-4 py-3 font-medium">Status</th>
                  <th className="px-4 py-3 font-medium">Mode</th>
                  <th className="px-4 py-3 font-medium">Artifact</th>
                  <th className="px-4 py-3 font-medium">Signer</th>
                  <th className="px-4 py-3 font-medium">Reported</th>
                </tr>
              </thead>
              <tbody>
                {verifications.content.map(v => {
                  const sCls = v.verificationStatus === 'VERIFIED' ? 'bg-green-500/15 text-green-400 border border-green-500/30'
                    : v.verificationStatus === 'FAILED' ? 'bg-red-500/15 text-red-400 border border-red-500/30'
                    : 'bg-amber-500/15 text-amber-400 border border-amber-500/30'
                  return (
                    <tr key={v.id} className="border-b border-sentinel-800/50 hover:bg-sentinel-850/50">
                      <td className="px-4 py-3"><span className={`badge ${sCls}`}>{v.verificationStatus.replace('_', ' ')}</span></td>
                      <td className="px-4 py-3"><span className="badge badge-info">{v.verificationMode}</span></td>
                      <td className="px-4 py-3 text-sentinel-400 font-mono text-xs">{v.artifactReference ? v.artifactReference.substring(v.artifactReference.lastIndexOf('@'), v.artifactReference.lastIndexOf('@') + 14) + '…' : '—'}</td>
                      <td className="px-4 py-3 text-sentinel-400 text-xs">{v.signerIdentity ? v.signerIdentity.substring(0, 30) + (v.signerIdentity.length > 30 ? '…' : '') : v.publicKeyFingerprint ? v.publicKeyFingerprint.substring(0, 12) + '…' : '—'}</td>
                      <td className="px-4 py-3 text-sentinel-400 text-xs">{new Date(v.reportedAt).toLocaleString()}</td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {/* Deployment history */}
      <div className="card overflow-hidden mb-4">
        <div className="px-5 py-4 border-b border-sentinel-800">
          <h3 className="text-sm font-medium text-sentinel-200">Deployment History</h3>
          <p className="text-xs text-sentinel-500 mt-0.5">Argo CD deployment events</p>
        </div>
        {deploymentsLoading ? (
          <div className="flex items-center justify-center py-8"><div className="w-6 h-6 border-2 border-accent-500 border-t-transparent rounded-full animate-spin" /></div>
        ) : !deployments || deployments.content.length === 0 ? (
          <div className="px-5 py-8 text-center text-sentinel-500 text-sm">No deployment records yet.</div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-sentinel-850 border-b border-sentinel-800">
                <tr className="text-left text-sentinel-400">
                  <th className="px-4 py-3 font-medium">Argo CD App</th>
                  <th className="px-4 py-3 font-medium">Environment</th>
                  <th className="px-4 py-3 font-medium">Image Digest</th>
                  <th className="px-4 py-3 font-medium">Sync</th>
                  <th className="px-4 py-3 font-medium">Health</th>
                  <th className="px-4 py-3 font-medium">Deployed</th>
                </tr>
              </thead>
              <tbody>
                {deployments.content.map(d => {
                  const syncCls = d.syncStatus === 'SYNCED' ? 'bg-green-500/15 text-green-400 border border-green-500/30'
                    : d.syncStatus === 'ERROR' ? 'bg-red-500/15 text-red-400 border border-red-500/30'
                    : 'bg-sentinel-700/40 text-sentinel-400 border border-sentinel-600/50'
                  const healthCls = d.healthStatus === 'HEALTHY' ? 'bg-green-500/15 text-green-400 border border-green-500/30'
                    : d.healthStatus === 'DEGRADED' ? 'bg-red-500/15 text-red-400 border border-red-500/30'
                    : 'bg-sentinel-700/40 text-sentinel-400 border border-sentinel-600/50'
                  return (
                    <tr key={d.id} className="border-b border-sentinel-800/50 hover:bg-sentinel-850/50">
                      <td className="px-4 py-3 text-sentinel-200">{d.argocdApplication}</td>
                      <td className="px-4 py-3"><span className="badge badge-info">{d.environment}</span></td>
                      <td className="px-4 py-3 text-sentinel-400 font-mono text-xs">
                        {d.imageDigest ? d.imageDigest.substring(0, 12) + '…' : '—'}
                        {d.releaseAssessmentId && (
                          <span className={`ml-1 ${d.digestMatchesAssessment ? 'text-green-400' : 'text-red-400'}`}>
                            {d.digestMatchesAssessment ? '✓' : '✗'}
                          </span>
                        )}
                      </td>
                      <td className="px-4 py-3"><span className={`badge ${syncCls}`}>{d.syncStatus}</span></td>
                      <td className="px-4 py-3"><span className={`badge ${healthCls}`}>{d.healthStatus}</span></td>
                      <td className="px-4 py-3 text-sentinel-400 text-xs">{new Date(d.deployedAt).toLocaleString()}</td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {/* Edit modal */}
      <ApplicationFormModal
        open={formOpen}
        onClose={() => setFormOpen(false)}
        onSaved={() => {
          setLoading(true)
          runApp(signal => fetchApp(signal), result => { setLoading(false); setApp(result) }, err => { setLoading(false); setError(extractApiError(err as Parameters<typeof extractApiError>[0]).message) })
          runPipelines(signal => fetchPipelineRuns(signal), result => { setPipelineLoading(false); setPipelineRuns(result) }, () => { setPipelineLoading(false) })
          runFindings(signal => fetchFindings(signal), result => { setFindingsLoading(false); setFindings(result) }, () => { setFindingsLoading(false) })
        }}
        app={app}
      />

      {/* Delete confirmation */}
      <ConfirmDialog
        open={deleteOpen}
        title="Delete Application"
        message={`Are you sure you want to delete "${app.name}" (${app.applicationKey})? This action cannot be undone.`}
        confirmLabel="Delete"
        destructive
        loading={deleting}
        onConfirm={handleDelete}
        onCancel={() => setDeleteOpen(false)}
      />
    </div>
  )
}
