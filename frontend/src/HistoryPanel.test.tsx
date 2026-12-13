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
})
