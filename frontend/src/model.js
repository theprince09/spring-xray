/** Strata: the horizontal bands the architecture is drawn in, top to bottom. */
export const BANDS = [
  { id: 'entry', label: 'Entry and config', kinds: ['APPLICATION', 'CONFIG'], tint: 'var(--band-entry)', color: 'var(--k-entry)' },
  { id: 'web', label: 'Controllers', kinds: ['CONTROLLER'], tint: 'var(--band-web)', color: 'var(--k-web)' },
  { id: 'service', label: 'Services and components', kinds: ['SERVICE', 'COMPONENT'], tint: 'var(--band-service)', color: 'var(--k-service)' },
  { id: 'data', label: 'Repositories', kinds: ['REPOSITORY'], tint: 'var(--band-data)', color: 'var(--k-data)' },
  { id: 'domain', label: 'Entities', kinds: ['ENTITY'], tint: 'var(--band-domain)', color: 'var(--k-domain)' },
  { id: 'other', label: 'Other classes', kinds: ['OTHER'], tint: 'var(--band-other)', color: 'var(--k-other)' },
];

export const KIND_LABEL = {
  APPLICATION: 'Application',
  CONTROLLER: 'Controller',
  SERVICE: 'Service',
  COMPONENT: 'Component',
  CONFIG: 'Configuration',
  REPOSITORY: 'Repository',
  ENTITY: 'Entity',
  OTHER: 'Other',
};

/** In plain-Java mode the bands hold guesses, so they get plainer names. */
export const PLAIN_BAND_LABEL = {
  entry: 'Entry point',
  web: 'UI and API',
  service: 'Services',
  data: 'Data access',
  domain: 'Model',
  other: 'Helpers and other classes',
};

export const EDGE_LABEL = {
  USES: 'uses',
  INJECTS: 'injects',
  MANAGES: 'manages',
  IMPLEMENTS: 'implements',
  EXTENDS: 'extends',
};

export function bandOf(kind) {
  return BANDS.find((b) => b.kinds.includes(kind));
}

/** "org.springframework.samples.petclinic.owner" → "petclinic.owner" */
export function shortPackage(pkg) {
  const parts = pkg.split('.');
  return parts.slice(-2).join('.');
}

export function sourceUrl(repo, file, line) {
  if (!repo?.blobUrl || !file) return null;
  return `${repo.blobUrl}${file}${line ? `#L${line}` : ''}`;
}
