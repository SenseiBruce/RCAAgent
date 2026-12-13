export function severityClass(severity: string): string {
  const s = (severity || '').toUpperCase()
  if (s.includes('CRIT')) return 'sev-critical'
  if (s.includes('HIGH')) return 'sev-high'
  if (s.includes('LOW')) return 'sev-low'
  return 'sev-medium'
}
