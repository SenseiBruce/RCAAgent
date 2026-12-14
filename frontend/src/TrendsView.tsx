import { useEffect, useState } from 'react'
import { maskSecrets } from './maskSecrets'
import { severityClass } from './severity'

export interface DayCount {
  date: string
  total: number
  bySeverity: Record<string, number>
}

export interface HotFile {
  path: string
  incidents: number
  lastSeen: string
  analysisIds: string[]
}

export interface RecurringIncident {
  issueDescription: string
  severity: string | null
  count: number
  firstSeen: string
  lastSeen: string
  analysisIds: string[]
}

export interface IncidentTrends {
  days: number
  zone: string
  total: number
  bySeverity: Record<string, number>
  bySource: Record<string, number>
  perDay: DayCount[]
  hotFiles: HotFile[]
  recurring: RecurringIncident[]
}

const DAY_OPTIONS = [7, 14, 30, 90]

function browserZone(): string | null {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || null
  } catch {
    return null
  }
}

function isTrends(value: unknown): value is IncidentTrends {
  const v = value as IncidentTrends | null
  return typeof v?.total === 'number' && Array.isArray(v?.perDay)
}

async function fetchTrends(days: number): Promise<IncidentTrends> {
  const params = new URLSearchParams({ days: String(days) })
  const zone = browserZone()
  if (zone) params.set('tz', zone)
  const response = await fetch(`/api/v1/rca/analyses/trends?${params.toString()}`)
  if (!response.ok) throw new Error(`HTTP ${response.status}`)
  const body: unknown = await response.json()
  if (!isTrends(body)) throw new Error('Unexpected response')
  return body
}

function shortDate(date: string): string {
  const d = new Date(`${date}T00:00:00`)
  return Number.isNaN(d.getTime())
    ? date
    : d.toLocaleDateString([], { month: 'short', day: 'numeric' })
}

function plural(n: number, word: string): string {
  return `${n} ${word}${n === 1 ? '' : 's'}`
}

/** The newest analysis behind a hot file or a recurring incident, for opening it. */
function newest(ids: string[]): string | undefined {
  return ids[0]
}

export default function TrendsView({ onOpen }: { onOpen: (id: string) => void }) {
  const [days, setDays] = useState(14)
  const [trends, setTrends] = useState<IncidentTrends | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)

  const changeDays = (next: number) => {
    setLoading(true)
    setError(null)
    setDays(next)
  }

  useEffect(() => {
    let active = true
    fetchTrends(days)
      .then((data) => {
        if (active) setTrends(data)
      })
      .catch(() => {
        if (active) {
          setTrends(null)
          setError('Could not load trends.')
        }
      })
      .finally(() => {
        if (active) setLoading(false)
      })
    return () => {
      active = false
    }
  }, [days])

  const peak = trends ? Math.max(1, ...trends.perDay.map((d) => d.total)) : 1
  const severities = trends ? Object.keys(trends.bySeverity) : []

  return (
    <div className="trends" data-testid="trends-view">
      <div className="trends-controls">
        <label>
          <span className="history-meta">Last </span>
          <select
            value={days}
            onChange={(e) => changeDays(Number(e.target.value))}
            aria-label="Days to show"
          >
            {DAY_OPTIONS.map((d) => (
              <option key={d} value={d}>
                {d} days
              </option>
            ))}
          </select>
        </label>
      </div>

      {error && (
        <p className="history-error" role="alert">
          {error}
        </p>
      )}

      {loading ? (
        <p className="history-empty">Loading…</p>
      ) : trends && trends.total === 0 ? (
        <p className="history-empty">No incidents in the last {trends.days} days.</p>
      ) : trends ? (
        <>
          <p className="trends-summary" data-testid="trends-summary">
            {plural(trends.total, 'incident')} in the last {trends.days} days
          </p>
          <div className="trends-severities">
            {severities.map((s) => (
              <span key={s} className={`severity-badge ${severityClass(s)}`}>
                {s} {trends.bySeverity[s]}
              </span>
            ))}
          </div>

          <div
            className="trends-chart"
            role="list"
            aria-label={`Incidents per day, last ${trends.days} days`}
          >
            {trends.perDay.map((d) => (
              <div
                key={d.date}
                className="trends-bar"
                role="listitem"
                aria-label={`${shortDate(d.date)}: ${plural(d.total, 'incident')}`}
                title={`${shortDate(d.date)}: ${plural(d.total, 'incident')}`}
              >
                <div className="trends-bar-stack" style={{ height: `${(d.total / peak) * 100}%` }}>
                  {severities
                    .filter((s) => (d.bySeverity[s] ?? 0) > 0)
                    .map((s) => (
                      <div
                        key={s}
                        className={`trends-bar-part ${severityClass(s)}`}
                        style={{ flexGrow: d.bySeverity[s] }}
                      />
                    ))}
                </div>
              </div>
            ))}
          </div>
          <div className="trends-axis history-meta">
            <span>{shortDate(trends.perDay[0]?.date ?? '')}</span>
            <span>{shortDate(trends.perDay[trends.perDay.length - 1]?.date ?? '')}</span>
          </div>

          {trends.recurring.length > 0 && (
            <div className="rca-section">
              <h4>Coming back</h4>
              <ul className="history-list">
                {trends.recurring.map((r) => (
                  <li key={r.analysisIds.join(',')}>
                    <button
                      type="button"
                      className="history-item"
                      onClick={() => {
                        const id = newest(r.analysisIds)
                        if (id) onOpen(id)
                      }}
                    >
                      <span className={`severity-badge ${severityClass(r.severity ?? '')}`}>
                        {r.count}×
                      </span>
                      <span className="history-item-text">
                        <span className="history-item-title">
                          {maskSecrets(r.issueDescription)}
                        </span>
                        <span className="history-meta">
                          {plural(r.count, 'time')} · last {shortDate(r.lastSeen.slice(0, 10))}
                        </span>
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          )}

          {trends.hotFiles.length > 0 && (
            <div className="rca-section">
              <h4>Files that keep coming up</h4>
              <ul className="history-list">
                {trends.hotFiles.map((f) => (
                  <li key={f.path}>
                    <button
                      type="button"
                      className="history-item"
                      onClick={() => {
                        const id = newest(f.analysisIds)
                        if (id) onOpen(id)
                      }}
                    >
                      <span className="history-item-text">
                        <span className="history-item-title trends-path">{f.path}</span>
                        <span className="history-meta">{plural(f.incidents, 'incident')}</span>
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </>
      ) : null}
    </div>
  )
}
