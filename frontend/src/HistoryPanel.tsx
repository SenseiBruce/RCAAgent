import { useCallback, useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { maskSecrets } from './maskSecrets'
import { severityClass } from './severity'
import TrendsView from './TrendsView'

export type Verdict = 'CORRECT' | 'PARTIAL' | 'WRONG'

export interface AnalysisSummary {
  id: string
  source: string
  createdAt: string
  issueDescription: string
  severity: string | null
  rootCause: string | null
  feedback?: Verdict | null
}

export interface AnalysisFeedback {
  verdict: Verdict
  note: string | null
  reviewedAt: string
}

interface FeedbackStats {
  total: number
  reviewed: number
  accuracy: number | null
}

interface SimilarAnalysis {
  id: string
  createdAt: string
  issueDescription: string
  severity: string | null
  feedback: Verdict | null
  score: number
}

interface SavedResult {
  rootCause: string
  severity: string
  evidenceFromLogs: string[]
  codeSnippets: { filePath: string; lineNumber: number; snippet: string }[]
  relatedCommits: { commitId: string; author: string; message: string }[]
  suspectCommits: { commitId: string; author: string; message: string; reasons: string[] }[]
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
  feedback?: AnalysisFeedback | null
}

const SEVERITIES = ['', 'CRITICAL', 'HIGH', 'MEDIUM', 'LOW']

const VERDICTS: { value: Verdict; label: string }[] = [
  { value: 'CORRECT', label: 'Correct' },
  { value: 'PARTIAL', label: 'Partly correct' },
  { value: 'WRONG', label: 'Wrong' }
]

const REVIEW_FILTERS = [
  { value: '', label: 'All reviews' },
  { value: 'none', label: 'Not reviewed' },
  { value: 'reviewed', label: 'Reviewed' },
  ...VERDICTS.map((v) => ({ value: v.value.toLowerCase(), label: v.label }))
]

const NOTE_LIMIT = 2000

function verdictLabel(verdict: Verdict): string {
  return VERDICTS.find((v) => v.value === verdict)?.label ?? verdict
}

function isStats(value: unknown): value is FeedbackStats {
  const v = value as FeedbackStats | null
  return typeof v?.reviewed === 'number' && typeof v?.total === 'number'
}

async function fetchStats(): Promise<FeedbackStats | null> {
  try {
    const response = await fetch('/api/v1/rca/analyses/stats')
    if (!response.ok) return null
    const body: unknown = await response.json()
    return isStats(body) ? body : null
  } catch {
    return null
  }
}

async function fetchSimilar(id: string): Promise<SimilarAnalysis[]> {
  try {
    const response = await fetch(`/api/v1/rca/analyses/${encodeURIComponent(id)}/similar?limit=5`)
    if (!response.ok) return []
    const body: unknown = await response.json()
    return Array.isArray(body) ? (body as SimilarAnalysis[]) : []
  } catch {
    return []
  }
}

async function fetchSummaries(q: string, sev: string, review = ''): Promise<AnalysisSummary[]> {
  const params = new URLSearchParams({ limit: '50' })
  if (q.trim()) params.set('q', q.trim())
  if (sev) params.set('severity', sev)
  if (review) params.set('feedback', review)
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
  const [review, setReview] = useState('')
  const [selected, setSelected] = useState<AnalysisRecord | null>(null)
  const [similar, setSimilar] = useState<SimilarAnalysis[]>([])
  const [stats, setStats] = useState<FeedbackStats | null>(null)
  const [verdict, setVerdict] = useState<Verdict | null>(null)
  const [note, setNote] = useState('')
  const [saving, setSaving] = useState(false)
  const [reviewMessage, setReviewMessage] = useState<string | null>(null)
  const [view, setView] = useState<'list' | 'trends'>('list')

  const load = useCallback(async (q: string, sev: string, rev: string) => {
    setLoading(true)
    setError(null)
    try {
      setItems(await fetchSummaries(q, sev, rev))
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
    void fetchStats().then((data) => {
      if (active) setStats(data)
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
      const record = (await response.json()) as AnalysisRecord
      setSelected(record)
      setVerdict(record.feedback?.verdict ?? null)
      setNote(record.feedback?.note ?? '')
      setReviewMessage(null)
      setSimilar([])
      setSimilar(await fetchSimilar(record.id))
    } catch {
      setError('Could not open that analysis.')
    }
  }

  const onSearch = (e: FormEvent) => {
    e.preventDefault()
    void load(query, severity, review)
  }

  const afterReview = async (record: AnalysisRecord) => {
    setSelected(record)
    setVerdict(record.feedback?.verdict ?? null)
    setNote(record.feedback?.note ?? '')
    setStats(await fetchStats())
    void load(query, severity, review)
  }

  const saveReview = async (e: FormEvent) => {
    e.preventDefault()
    if (!selected || !verdict) return
    setSaving(true)
    setReviewMessage(null)
    try {
      const response = await fetch(
        `/api/v1/rca/analyses/${encodeURIComponent(selected.id)}/feedback`,
        {
          method: 'PUT',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ verdict, note: note.trim() || null })
        }
      )
      if (!response.ok) throw new Error(`HTTP ${response.status}`)
      await afterReview((await response.json()) as AnalysisRecord)
      setReviewMessage('Review saved.')
    } catch {
      setReviewMessage('Could not save the review.')
    } finally {
      setSaving(false)
    }
  }

  const removeReview = async () => {
    if (!selected) return
    setSaving(true)
    setReviewMessage(null)
    try {
      const response = await fetch(
        `/api/v1/rca/analyses/${encodeURIComponent(selected.id)}/feedback`,
        { method: 'DELETE' }
      )
      if (!response.ok) throw new Error(`HTTP ${response.status}`)
      await afterReview((await response.json()) as AnalysisRecord)
      setReviewMessage('Review removed.')
    } catch {
      setReviewMessage('Could not remove the review.')
    } finally {
      setSaving(false)
    }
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
          {selected.result.suspectCommits?.length > 0 && (
            <div className="rca-section">
              <h4>Suspect changes</h4>
              <ul>
                {selected.result.suspectCommits.map((c, idx) => (
                  <li key={idx}>
                    <code>{c.commitId}</code> {maskSecrets(c.message)} ({c.author})
                    {c.reasons?.length > 0 && (
                      <div className="history-meta">{c.reasons.join('; ')}</div>
                    )}
                  </li>
                ))}
              </ul>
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

          <form className="rca-section history-review" onSubmit={(e) => void saveReview(e)}>
            <h4>Review</h4>
            {selected.feedback && (
              <p className="history-meta">
                {verdictLabel(selected.feedback.verdict)} · reviewed{' '}
                {formatDate(selected.feedback.reviewedAt)}
              </p>
            )}
            <div className="history-verdicts" role="group" aria-label="Was this analysis right?">
              {VERDICTS.map((v) => (
                <button
                  key={v.value}
                  type="button"
                  className={`chip-btn verdict-btn verdict-${v.value.toLowerCase()}`}
                  aria-pressed={verdict === v.value}
                  onClick={() => setVerdict(v.value)}
                >
                  {v.label}
                </button>
              ))}
            </div>
            <textarea
              value={note}
              onChange={(e) => setNote(e.target.value)}
              maxLength={NOTE_LIMIT}
              rows={3}
              placeholder="What was the real cause? (optional)"
              aria-label="Review note"
            />
            <div className="history-actions">
              <button type="submit" className="chip-btn" disabled={!verdict || saving}>
                Save review
              </button>
              {selected.feedback && (
                <button
                  type="button"
                  className="chip-btn"
                  disabled={saving}
                  onClick={() => void removeReview()}
                >
                  Remove review
                </button>
              )}
            </div>
            {reviewMessage && (
              <p className="history-meta" role="status">
                {reviewMessage}
              </p>
            )}
          </form>

          <div className="history-actions">
            <a
              className="chip-btn"
              href={`/api/v1/rca/analyses/${encodeURIComponent(selected.id)}/postmortem?download=true`}
              download
            >
              Download postmortem
            </a>
          </div>

          {similar.length > 0 && (
            <div className="rca-section">
              <h4>Similar past incidents</h4>
              <ul className="history-list">
                {similar.map((s) => (
                  <li key={s.id}>
                    <button
                      type="button"
                      className="history-item"
                      onClick={() => void open(s.id)}
                    >
                      <span className={`severity-badge ${severityClass(s.severity ?? '')}`}>
                        {s.severity || 'UNKNOWN'}
                      </span>
                      <span className="history-item-text">
                        <span className="history-item-title">
                          {maskSecrets(s.issueDescription)}
                        </span>
                        <span className="history-meta">
                          {formatDate(s.createdAt)} · {Math.round(s.score * 100)}% similar
                          {s.feedback ? ` · ${verdictLabel(s.feedback)}` : ''}
                        </span>
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
      ) : (
        <>
          <div className="history-tabs" role="group" aria-label="View">
            <button
              type="button"
              className="chip-btn"
              aria-pressed={view === 'list'}
              onClick={() => setView('list')}
            >
              List
            </button>
            <button
              type="button"
              className="chip-btn"
              aria-pressed={view === 'trends'}
              onClick={() => setView('trends')}
            >
              Trends
            </button>
          </div>

          {view === 'trends' ? (
            <TrendsView onOpen={(id) => void open(id)} />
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
                <select
                  value={review}
                  onChange={(e) => setReview(e.target.value)}
                  aria-label="Filter by review"
                >
                  {REVIEW_FILTERS.map((r) => (
                    <option key={r.value} value={r.value}>
                      {r.label}
                    </option>
                  ))}
                </select>
                <button type="submit" className="chip-btn">
                  Search
                </button>
              </form>

              {stats && stats.reviewed > 0 && (
                <p className="history-meta" data-testid="history-stats">
                  {stats.reviewed} of {stats.total} reviewed
                  {stats.accuracy !== null && ` · ${Math.round(stats.accuracy * 100)}% right`}
                </p>
              )}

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
                            {item.feedback ? ` · ${verdictLabel(item.feedback)}` : ''}
                          </span>
                        </span>
                      </button>
                    </li>
                  ))}
                </ul>
              )}
            </>
          )}
        </>
      )}
    </aside>
  )
}
