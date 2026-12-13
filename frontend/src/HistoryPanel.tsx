import { useCallback, useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { maskSecrets } from './maskSecrets'
import { severityClass } from './severity'

export interface AnalysisSummary {
  id: string
  source: string
  createdAt: string
  issueDescription: string
  severity: string | null
  rootCause: string | null
}

interface SavedResult {
  rootCause: string
  severity: string
  evidenceFromLogs: string[]
  codeSnippets: { filePath: string; lineNumber: number; snippet: string }[]
  relatedCommits: { commitId: string; author: string; message: string }[]
  recommendations: string[]
}

export interface AnalysisRecord {
  id: string
  source: string
  createdAt: string
  issueDescription: string
  repoPath: string | null
  branch: string | null
  result: SavedResult
}

const SEVERITIES = ['', 'CRITICAL', 'HIGH', 'MEDIUM', 'LOW']

async function fetchSummaries(q: string, sev: string): Promise<AnalysisSummary[]> {
  const params = new URLSearchParams({ limit: '50' })
  if (q.trim()) params.set('q', q.trim())
  if (sev) params.set('severity', sev)
  const response = await fetch(`/api/v1/rca/analyses?${params.toString()}`)
  if (!response.ok) throw new Error(`HTTP ${response.status}`)
  return (await response.json()) as AnalysisSummary[]
}

function formatDate(iso: string): string {
  const d = new Date(iso)
  return Number.isNaN(d.getTime())
    ? iso
    : d.toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })
}

export default function HistoryPanel({ onClose }: { onClose: () => void }) {
  const [query, setQuery] = useState('')
  const [severity, setSeverity] = useState('')
  const [items, setItems] = useState<AnalysisSummary[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [selected, setSelected] = useState<AnalysisRecord | null>(null)

  const load = useCallback(async (q: string, sev: string) => {
    setLoading(true)
    setError(null)
    try {
      setItems(await fetchSummaries(q, sev))
    } catch {
      setError('Could not load past analyses.')
      setItems([])
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    let active = true
    fetchSummaries('', '')
      .then((data) => {
        if (active) setItems(data)
      })
      .catch(() => {
        if (active) setError('Could not load past analyses.')
      })
      .finally(() => {
        if (active) setLoading(false)
      })
    return () => {
      active = false
    }
  }, [])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  const open = async (id: string) => {
    setError(null)
    try {
      const response = await fetch(`/api/v1/rca/analyses/${encodeURIComponent(id)}`)
      if (!response.ok) throw new Error(`HTTP ${response.status}`)
      setSelected((await response.json()) as AnalysisRecord)
    } catch {
      setError('Could not open that analysis.')
    }
  }

  const onSearch = (e: FormEvent) => {
    e.preventDefault()
    void load(query, severity)
  }

  return (
    <aside className="history-panel" role="dialog" aria-label="Past analyses">
      <div className="history-header">
        {selected ? (
          <button type="button" className="chip-btn" onClick={() => setSelected(null)}>
            ← Back
          </button>
        ) : (
          <h2>Past analyses</h2>
        )}
        <button
          type="button"
          className="history-close"
          onClick={onClose}
          aria-label="Close past analyses"
        >
          ×
        </button>
      </div>

      {error && (
        <p className="history-error" role="alert">
          {error}
        </p>
      )}

      {selected ? (
        <div className="history-detail" data-testid="history-detail">
          <div className="rca-card-header">
            <span className={`severity-badge ${severityClass(selected.result.severity)}`}>
              {selected.result.severity || 'UNKNOWN'}
            </span>
            <span className="history-meta">
              {formatDate(selected.createdAt)} · {selected.source}
            </span>
          </div>
          <p className="history-issue">{maskSecrets(selected.issueDescription)}</p>
          {(selected.repoPath || selected.branch) && (
            <p className="history-meta">
              {selected.repoPath}
              {selected.branch ? ` @ ${selected.branch}` : ''}
            </p>
          )}
          <div className="rca-section">
            <h4>Root cause</h4>
            <p className="rca-root-cause">{maskSecrets(selected.result.rootCause ?? '')}</p>
          </div>
          {selected.result.evidenceFromLogs?.length > 0 && (
            <div className="rca-section">
              <h4>Evidence</h4>
              <ul>
                {selected.result.evidenceFromLogs.map((item, idx) => (
                  <li key={idx}>{maskSecrets(item)}</li>
                ))}
              </ul>
            </div>
          )}
          {selected.result.recommendations?.length > 0 && (
            <div className="rca-section">
              <h4>Recommendations</h4>
              <ul>
                {selected.result.recommendations.map((item, idx) => (
                  <li key={idx}>{maskSecrets(item)}</li>
                ))}
              </ul>
            </div>
          )}
          {selected.result.codeSnippets?.length > 0 && (
            <div className="rca-section">
              <h4>Code</h4>
              {selected.result.codeSnippets.map((s, idx) => (
                <div key={idx} className="snippet-block">
                  <div className="snippet-meta">
                    <code>
                      {s.filePath}:{s.lineNumber}
                    </code>
                  </div>
                  <pre>
                    <code>{maskSecrets(s.snippet)}</code>
                  </pre>
                </div>
              ))}
            </div>
          )}
          {selected.result.relatedCommits?.length > 0 && (
            <div className="rca-section">
              <h4>Related commits</h4>
              <ul>
                {selected.result.relatedCommits.map((c, idx) => (
                  <li key={idx}>
                    <code>{c.commitId}</code> {maskSecrets(c.message)} ({c.author})
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
      ) : (
        <>
          <form className="history-search" onSubmit={onSearch}>
            <input
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search description or root cause"
              aria-label="Search past analyses"
            />
            <select
              value={severity}
              onChange={(e) => setSeverity(e.target.value)}
              aria-label="Filter by severity"
            >
              {SEVERITIES.map((s) => (
                <option key={s} value={s}>
                  {s || 'All severities'}
                </option>
              ))}
            </select>
            <button type="submit" className="chip-btn">
              Search
            </button>
          </form>

          {loading ? (
            <p className="history-empty">Loading…</p>
          ) : items.length === 0 && !error ? (
            <p className="history-empty">No saved analyses yet.</p>
          ) : (
            <ul className="history-list">
              {items.map((item) => (
                <li key={item.id}>
                  <button
                    type="button"
                    className="history-item"
                    onClick={() => void open(item.id)}
                  >
                    <span className={`severity-badge ${severityClass(item.severity ?? '')}`}>
                      {item.severity || 'UNKNOWN'}
                    </span>
                    <span className="history-item-text">
                      <span className="history-item-title">{maskSecrets(item.issueDescription)}</span>
                      {item.rootCause && (
                        <span className="history-item-cause">{maskSecrets(item.rootCause)}</span>
                      )}
                      <span className="history-meta">
                        {formatDate(item.createdAt)} · {item.source}
                      </span>
                    </span>
                  </button>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </aside>
  )
}
