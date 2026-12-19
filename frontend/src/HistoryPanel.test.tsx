import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import HistoryPanel from './HistoryPanel'

function jsonResponse(body: unknown, ok = true, status = 200): Response {
  return {
    ok,
    status,
    json: async () => body,
    text: async () => JSON.stringify(body)
  } as Response
}

const SUMMARY = {
  id: 'abc-123',
  source: 'api',
  createdAt: '2026-12-13T10:00:00Z',
  issueDescription: 'Login fails with NPE',
  severity: 'HIGH',
  rootCause: 'User is null in AuthService'
}

const RECORD = {
  id: 'abc-123',
  source: 'api',
  createdAt: '2026-12-13T10:00:00Z',
  issueDescription: 'Login fails with NPE',
  repoPath: 'https://github.com/acme/app.git',
  branch: 'main',
  result: {
    rootCause: 'User is null in AuthService',
    severity: 'HIGH',
    evidenceFromLogs: ['NullPointerException at AuthService.login'],
    codeSnippets: [{ filePath: 'AuthService.java', lineNumber: 42, snippet: 'user.getName()' }],
    relatedCommits: [{ commitId: 'deadbee', author: 'dev', message: 'Refactor login' }],
    recommendations: ['Add a null check before reading the user']
  }
}

describe('HistoryPanel', () => {
  beforeEach(() => {
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) =>
        Promise.resolve(
          url.startsWith('/api/v1/rca/analyses/') ? jsonResponse(RECORD) : jsonResponse([SUMMARY])
        )
      )
    )
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('lists saved analyses on open', async () => {
    render(<HistoryPanel onClose={() => {}} />)
    expect(await screen.findByText('Login fails with NPE')).toBeInTheDocument()
    expect(screen.getByText('User is null in AuthService')).toBeInTheDocument()
    expect(fetch).toHaveBeenCalledWith('/api/v1/rca/analyses?limit=50')
  })

  it('shows an empty state when nothing is saved', async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse([]))
    render(<HistoryPanel onClose={() => {}} />)
    expect(await screen.findByText('No saved analyses yet.')).toBeInTheDocument()
  })

  it('searches with the query and severity filter', async () => {
    const user = userEvent.setup()
    render(<HistoryPanel onClose={() => {}} />)
    await screen.findByText('Login fails with NPE')

    await user.type(screen.getByLabelText('Search past analyses'), 'timeout')
    await user.selectOptions(screen.getByLabelText('Filter by severity'), 'CRITICAL')
    await user.click(screen.getByRole('button', { name: 'Search' }))

    await waitFor(() => {
      expect(fetch).toHaveBeenCalledWith('/api/v1/rca/analyses?limit=50&q=timeout&severity=CRITICAL')
    })
  })

  it('opens the full analysis and goes back to the list', async () => {
    const user = userEvent.setup()
    render(<HistoryPanel onClose={() => {}} />)
    await user.click(await screen.findByText('Login fails with NPE'))

    const detail = await screen.findByTestId('history-detail')
    expect(detail).toHaveTextContent('Add a null check before reading the user')
    expect(detail).toHaveTextContent('AuthService.java:42')
    expect(detail).toHaveTextContent('deadbee')
    expect(fetch).toHaveBeenCalledWith('/api/v1/rca/analyses/abc-123')

    await user.click(screen.getByRole('button', { name: '← Back' }))
    expect(await screen.findByLabelText('Search past analyses')).toBeInTheDocument()
  })

  it('shows an error when the list cannot load', async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse({}, false, 500))
    render(<HistoryPanel onClose={() => {}} />)
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load past analyses.')
  })

  it('closes on Escape and on the close button', async () => {
    const user = userEvent.setup()
    const onClose = vi.fn()
    render(<HistoryPanel onClose={onClose} />)
    await screen.findByText('Login fails with NPE')
    await user.keyboard('{Escape}')
    await user.click(screen.getByLabelText('Close past analyses'))
    expect(onClose).toHaveBeenCalledTimes(2)
  })

  it('masks GitHub tokens in saved text', async () => {
    const user = userEvent.setup()
    const token = 'ghp_abcdefghijklmnop1234'
    vi.mocked(fetch).mockImplementation((url) =>
      Promise.resolve(
        String(url).startsWith('/api/v1/rca/analyses/')
          ? jsonResponse({ ...RECORD, issueDescription: `Push fails with ${token}` })
          : jsonResponse([{ ...SUMMARY, issueDescription: `Push fails with ${token}` }])
      )
    )
    render(<HistoryPanel onClose={() => {}} />)

    await user.click(await screen.findByText(/Push fails with ghp_•+/))
    const detail = await screen.findByTestId('history-detail')
    expect(detail).toHaveTextContent('Push fails with ghp_')
    expect(detail).not.toHaveTextContent(token)
  })

  it('shows the suspect changes of a saved analysis', async () => {
    const user = userEvent.setup()
    const withSuspects = {
      ...RECORD,
      result: {
        ...RECORD.result,
        suspectCommits: [
          {
            commitId: 'deadbee1',
            author: 'dev',
            message: 'Refactor login',
            timestamp: '2026-12-13T09:00:00Z',
            reasons: ['last changed the lines around AuthService.java:42', 'changed AuthService.java']
          }
        ]
      }
    }
    vi.mocked(fetch).mockImplementation((url) =>
      Promise.resolve(
        String(url).startsWith('/api/v1/rca/analyses/')
          ? jsonResponse(withSuspects)
          : jsonResponse([SUMMARY])
      )
    )
    render(<HistoryPanel onClose={() => {}} />)

    await user.click(await screen.findByText('Login fails with NPE'))
    const detail = await screen.findByTestId('history-detail')
    expect(detail).toHaveTextContent('Suspect changes')
    expect(detail).toHaveTextContent('deadbee1 Refactor login (dev)')
    expect(
      screen.getByText(
        'last changed the lines around AuthService.java:42; changed AuthService.java'
      )
    ).toBeInTheDocument()
  })

  it('leaves out suspect changes when an analysis has none', async () => {
    const user = userEvent.setup()
    render(<HistoryPanel onClose={() => {}} />)

    await user.click(await screen.findByText('Login fails with NPE'))
    const detail = await screen.findByTestId('history-detail')
    expect(detail).not.toHaveTextContent('Suspect changes')
  })

  describe('reviews, similar incidents and postmortems', () => {
    const REVIEWED = {
      ...RECORD,
      feedback: { verdict: 'WRONG', note: 'It was the cache', reviewedAt: '2026-12-13T12:00:00Z' }
    }
    const SIMILAR = [
      {
        id: 'old-1',
        createdAt: '2026-11-02T09:00:00Z',
        issueDescription: 'Login NPE after deploy',
        severity: 'HIGH',
        feedback: 'CORRECT',
        score: 0.42
      }
    ]

    function route(
      overrides: Record<string, (init?: RequestInit) => Response> = {}
    ): ReturnType<typeof vi.fn> {
      const mock = vi.fn((url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        const key = `${method} ${url}`
        if (overrides[key]) return Promise.resolve(overrides[key](init))
        if (url === '/api/v1/rca/analyses/stats') {
          return Promise.resolve(
            jsonResponse({ total: 8, reviewed: 4, correct: 2, partial: 1, wrong: 1, accuracy: 0.625 })
          )
        }
        if (url.endsWith('/similar?limit=5')) return Promise.resolve(jsonResponse(SIMILAR))
        if (url.startsWith('/api/v1/rca/analyses/')) return Promise.resolve(jsonResponse(RECORD))
        return Promise.resolve(jsonResponse([{ ...SUMMARY, feedback: 'PARTIAL' }]))
      })
      vi.stubGlobal('fetch', mock)
      return mock
    }

    it('shows review stats and each analysis review, and filters by review', async () => {
      const user = userEvent.setup()
      const mock = route()
      render(<HistoryPanel onClose={() => {}} />)

      expect(await screen.findByTestId('history-stats')).toHaveTextContent('4 of 8 reviewed · 63% right')
      expect(screen.getByText(/· Partly correct/)).toBeInTheDocument()

      await user.selectOptions(screen.getByLabelText('Filter by review'), 'none')
      await user.click(screen.getByRole('button', { name: 'Search' }))
      await waitFor(() => {
        expect(mock).toHaveBeenCalledWith('/api/v1/rca/analyses?limit=50&feedback=none')
      })
    })

    it('saves a review with a note', async () => {
      const user = userEvent.setup()
      const mock = route({ 'PUT /api/v1/rca/analyses/abc-123/feedback': () => jsonResponse(REVIEWED) })
      render(<HistoryPanel onClose={() => {}} />)
      await user.click(await screen.findByText('Login fails with NPE'))
      await screen.findByTestId('history-detail')

      const save = screen.getByRole('button', { name: 'Save review' })
      expect(save).toBeDisabled()
      await user.click(screen.getByRole('button', { name: 'Wrong' }))
      await user.type(screen.getByLabelText('Review note'), '  It was the cache ')
      await user.click(save)

      expect(await screen.findByRole('status')).toHaveTextContent('Review saved.')
      const put = mock.mock.calls.find(([, init]) => init?.method === 'PUT')
      expect(put?.[0]).toBe('/api/v1/rca/analyses/abc-123/feedback')
      expect(JSON.parse(String(put?.[1]?.body))).toEqual({ verdict: 'WRONG', note: 'It was the cache' })
      expect(screen.getByRole('button', { name: 'Wrong' })).toHaveAttribute('aria-pressed', 'true')
      expect(screen.getByTestId('history-detail')).toHaveTextContent('Wrong · reviewed')
    })

    it('removes an existing review', async () => {
      const user = userEvent.setup()
      const mock = route({
        'GET /api/v1/rca/analyses/abc-123': () => jsonResponse(REVIEWED),
        'DELETE /api/v1/rca/analyses/abc-123/feedback': () => jsonResponse(RECORD)
      })
      render(<HistoryPanel onClose={() => {}} />)
      await user.click(await screen.findByText('Login fails with NPE'))

      expect(await screen.findByLabelText('Review note')).toHaveValue('It was the cache')
      await user.click(screen.getByRole('button', { name: 'Remove review' }))

      expect(await screen.findByRole('status')).toHaveTextContent('Review removed.')
      expect(mock).toHaveBeenCalledWith('/api/v1/rca/analyses/abc-123/feedback', {
        method: 'DELETE'
      })
      expect(screen.queryByRole('button', { name: 'Remove review' })).not.toBeInTheDocument()
    })

    it('shows an error when the review cannot be saved', async () => {
      const user = userEvent.setup()
      route({
        'PUT /api/v1/rca/analyses/abc-123/feedback': () => jsonResponse({}, false, 500)
      })
      render(<HistoryPanel onClose={() => {}} />)
      await user.click(await screen.findByText('Login fails with NPE'))
      await user.click(await screen.findByRole('button', { name: 'Correct' }))
      await user.click(screen.getByRole('button', { name: 'Save review' }))

      expect(await screen.findByRole('status')).toHaveTextContent('Could not save the review.')
    })

    it('lists similar past incidents and opens one', async () => {
      const user = userEvent.setup()
      const mock = route()
      render(<HistoryPanel onClose={() => {}} />)
      await user.click(await screen.findByText('Login fails with NPE'))

      const similar = await screen.findByText('Login NPE after deploy')
      expect(screen.getByText(/42% similar · Correct/)).toBeInTheDocument()
      await user.click(similar)
      await waitFor(() => {
        expect(mock).toHaveBeenCalledWith('/api/v1/rca/analyses/old-1')
      })
    })

    it('links to the postmortem download', async () => {
      const user = userEvent.setup()
      route()
      render(<HistoryPanel onClose={() => {}} />)
      await user.click(await screen.findByText('Login fails with NPE'))

      const link = await screen.findByRole('link', { name: 'Download postmortem' })
      expect(link).toHaveAttribute('href', '/api/v1/rca/analyses/abc-123/postmortem?download=true')
      expect(link).toHaveAttribute('download')
    })
  })

  it('switches to trends and opens an analysis from them', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) => {
        if (url.startsWith('/api/v1/rca/analyses/trends')) {
          return Promise.resolve(
            jsonResponse({
              days: 14,
              zone: 'UTC',
              total: 2,
              bySeverity: { HIGH: 2 },
              bySource: { api: 2 },
              perDay: [{ date: '2026-12-13', total: 2, bySeverity: { HIGH: 2 } }],
              hotFiles: [],
              recurring: [
                {
                  issueDescription: 'Login fails with NPE',
                  severity: 'HIGH',
                  count: 2,
                  firstSeen: '2026-12-12T10:00:00Z',
                  lastSeen: '2026-12-13T10:00:00Z',
                  analysisIds: ['abc-123', 'old-1']
                }
              ]
            })
          )
        }
        return Promise.resolve(
          url.startsWith('/api/v1/rca/analyses/') ? jsonResponse(RECORD) : jsonResponse([SUMMARY])
        )
      })
    )
    render(<HistoryPanel onClose={() => {}} />)
    await screen.findByText('Login fails with NPE')

    await userEvent.click(screen.getByRole('button', { name: 'Trends' }))
    expect(screen.getByRole('button', { name: 'Trends' })).toHaveAttribute('aria-pressed', 'true')
    expect(await screen.findByTestId('trends-summary')).toHaveTextContent('2 incidents')
    expect(screen.queryByLabelText('Search past analyses')).not.toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: /2×/ }))
    expect(await screen.findByTestId('history-detail')).toBeInTheDocument()
  })
})
