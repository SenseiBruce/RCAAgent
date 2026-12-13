const GITHUB_TOKEN_RE = /\b(ghp_[A-Za-z0-9_]{8,}|github_pat_[A-Za-z0-9_]{8,})\b/g

export function maskSecrets(text: string): string {
  return text.replace(GITHUB_TOKEN_RE, (match) => {
    const prefix = match.startsWith('github_pat_') ? 'github_pat_' : 'ghp_'
    return `${prefix}${'•'.repeat(12)}`
  })
}
