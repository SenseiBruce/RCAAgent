import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import TrendsView from './TrendsView'

function jsonResponse(body: unknown, ok = true, status = 200): Response {
  return { ok, status, json: async () => body } as Response
}

const TRENDS = {
  days: 7,
  zone: 'UTC',
  total: 3,
  bySeverity: { HIGH: 2, LOW: 1 },
  bySource: { api: 3 },
  perDay: [
    { date: '2026-12-12', total: 1, bySeverity: { HIGH: 1, LOW: 0 } },
    { date: '2026-12-13', total: 2, bySeverity: { HIGH: 1, LOW: 1 } }
  ],
  hotFiles: [
    {
      path: 'src/main/java/CheckoutRepository.java',
      incidents: 2,
      lastSeen: '2026-12-13T09:00:00Z',
      analysisIds: ['a', 'b']
    }
  ],
  recurring: [
    {
      issueDescription: 'Connection pool exhausted',
      severity: 'HIGH',
      count: 2,
      firstSeen: '2026-12-12T09:00:00Z',
      lastSeen: '2026-12-13T09:00:00Z',
      analysisIds: ['a', 'b']
    }
  ]
}

describe('TrendsView', () => {
  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('shows counts, a bar per day, recurring incidents and hot files', async () => {
    const fetchMock = vi.fn((url: string) => {
      void url
      return Promise.resolve(jsonResponse(TRENDS))
    })
    vi.stubGlobal('fetch', fetchMock)
    const onOpen = vi.fn()
    render(<TrendsView onOpen={onOpen} />)

    expect(await screen.findByTestId('trends-summary')).toHaveTextContent(
      '3 incidents in the last 7 days'
    )
    expect(fetchMock.mock.calls[0][0]).toMatch(/^\/api\/v1\/rca\/analyses\/trends\?days=14/)
    expect(screen.getAllByRole('listitem', { name: /incident/ })).toHaveLength(2)
    expect(screen.getByText('HIGH 2')).toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: /Connection pool exhausted/ }))
    expect(onOpen).toHaveBeenCalledWith('a')
    await userEvent.click(screen.getByRole('button', { name: /CheckoutRepository\.java/ }))
    expect(onOpen).toHaveBeenCalledTimes(2)
  })

  it('asks again when the days change', async () => {
    const fetchMock = vi.fn(() => Promise.resolve(jsonResponse(TRENDS)))
    vi.stubGlobal('fetch', fetchMock)
    render(<TrendsView onOpen={() => {}} />)
    await screen.findByTestId('trends-summary')

    await userEvent.selectOptions(screen.getByLabelText('Days to show'), '30')

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2))
    const calls = fetchMock.mock.calls as unknown as [string][]
    expect(calls[1][0]).toContain('days=30')
  })

  it('says when there are no incidents or the request fails', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() => Promise.resolve(jsonResponse({ ...TRENDS, total: 0, perDay: [] })))
    )
    render(<TrendsView onOpen={() => {}} />)
    expect(await screen.findByText('No incidents in the last 7 days.')).toBeInTheDocument()
    cleanup()

    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(jsonResponse({}, false, 500))))
    render(<TrendsView onOpen={() => {}} />)
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load trends.')
  })
})
