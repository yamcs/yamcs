import { HistoryInfo, SpaceSystem } from '@yamcs/webapp-sdk';

/**
 * Reading the changelog a mission database carries in its XTCE headers.
 *
 * HistorySet has one entry per release. NoteSet has free-text notes; a
 * note that starts with "MDB-Change/1 " is followed by one JSON object
 * describing one changed item of one release, written by the mission's MDB
 * tooling. Any other note is shown as plain text.
 */

export const CHANGE_NOTE_PREFIX = 'MDB-Change/1 ';

export type ChangeKind = 'added' | 'modified' | 'removed';

export interface FieldChange {
  path: string;
  old: unknown;
  new: unknown;
}

export interface Change {
  /** Unique within the page; used for tracking and for the open/closed state. */
  id: string;
  /** Release version as written by the producer, for example "v0.14.0". */
  release: string;
  change: ChangeKind;
  /** parameter, telecommand, parameter_report or event_report. */
  kind: string;
  name: string;
  /** Previous name, when the item was renamed. */
  was?: string;
  by?: string;
  at?: string;
  fields: FieldChange[];
  /** The space system whose header carries the note. */
  system: string;
  systemQualifiedName: string;
}

export interface PlainNote {
  system: string;
  text: string;
}

export interface Release {
  /** Version as HistorySet has it: digits first, for example "0.14.0". */
  version: string;
  date?: string;
  message?: string;
  author?: string;
  /** Number of change notes for this release, over all space systems. */
  changeCount: number;
}

export interface SystemHistory {
  name: string;
  qualifiedName: string;
  version?: string;
  authors: string[];
  history: HistoryInfo[];
}

export const KIND_LABELS: { [kind: string]: string } = {
  parameter: 'Parameter',
  telecommand: 'Telecommand',
  parameter_report: 'Parameter report',
  event_report: 'Event report',
};

export const CHANGE_MARKS: { [change in ChangeKind]: string } = {
  added: '+',
  modified: '~',
  removed: '−',
};

const CHANGE_KINDS: ChangeKind[] = ['added', 'modified', 'removed'];

/**
 * "v0.14.0" and "0.14.0" are the same release: a History version has to
 * start with a digit, the producer's own label does not.
 */
export function normalizeVersion(version: string | undefined): string {
  return (version ?? '').trim().replace(/^[^0-9]+/, '');
}

export function compareVersions(a: string, b: string): number {
  const left = normalizeVersion(a).split('.');
  const right = normalizeVersion(b).split('.');
  for (let i = 0; i < Math.max(left.length, right.length); i++) {
    const l = left[i] ?? '0';
    const r = right[i] ?? '0';
    const ln = Number(l);
    const rn = Number(r);
    if (!Number.isNaN(ln) && !Number.isNaN(rn)) {
      if (ln !== rn) {
        return ln < rn ? -1 : 1;
      }
    } else if (l !== r) {
      return l < r ? -1 : 1;
    }
  }
  return 0;
}

/** Every space system below the given ones, parents first, without the built-in "yamcs" tree. */
export function flattenSystems(systems: SpaceSystem[]): SpaceSystem[] {
  const result: SpaceSystem[] = [];
  const visit = (system: SpaceSystem) => {
    result.push(system);
    for (const sub of system.sub ?? []) {
      visit(sub);
    }
  };
  for (const system of systems) {
    if (system.name !== 'yamcs') {
      visit(system);
    }
  }
  return result;
}

/** One change note as a Change, or null when the note is not one. */
export function parseChangeNote(
  note: string,
  system: SpaceSystem,
  index: number,
): Change | null {
  if (!note.startsWith(CHANGE_NOTE_PREFIX)) {
    return null;
  }
  let body: any;
  try {
    body = JSON.parse(note.substring(CHANGE_NOTE_PREFIX.length));
  } catch {
    return null;
  }
  if (
    !body ||
    typeof body !== 'object' ||
    typeof body.name !== 'string' ||
    typeof body.release !== 'string' ||
    !CHANGE_KINDS.includes(body.change)
  ) {
    return null;
  }
  const fields: FieldChange[] = Array.isArray(body.fields)
    ? body.fields
        .filter((field: any) => field && typeof field.path === 'string')
        .map((field: any) => ({
          path: field.path,
          old: field.old ?? null,
          new: field.new ?? null,
        }))
    : [];
  return {
    id: `${system.qualifiedName}#${index}`,
    release: body.release,
    change: body.change,
    kind: typeof body.kind === 'string' ? body.kind : 'item',
    name: body.name,
    was: typeof body.was === 'string' ? body.was : undefined,
    by: typeof body.by === 'string' ? body.by : undefined,
    at: typeof body.at === 'string' ? body.at : undefined,
    fields,
    system: system.name,
    systemQualifiedName: system.qualifiedName,
  };
}

export function collectChanges(systems: SpaceSystem[]): {
  changes: Change[];
  plainNotes: PlainNote[];
} {
  const changes: Change[] = [];
  const plainNotes: PlainNote[] = [];
  for (const system of systems) {
    (system.notes ?? []).forEach((note, index) => {
      const change = parseChangeNote(note, system, index);
      if (change) {
        changes.push(change);
      } else {
        plainNotes.push({ system: system.name, text: note });
      }
    });
  }
  return { changes, plainNotes };
}

/**
 * The releases the database knows about, newest first. The history of
 * the outermost space system that has one describes whole releases; a
 * release that only a nested system mentions is added from there.
 */
export function collectReleases(
  systems: SpaceSystem[],
  changes: Change[],
): Release[] {
  const counts = new Map<string, number>();
  for (const change of changes) {
    const version = normalizeVersion(change.release);
    counts.set(version, (counts.get(version) ?? 0) + 1);
  }
  const releases = new Map<string, Release>();
  for (const system of systems) {
    for (const entry of system.history ?? []) {
      const version = normalizeVersion(entry.version);
      if (version && !releases.has(version)) {
        releases.set(version, {
          version,
          date: entry.date?.trim() || undefined,
          message: entry.message?.trim() || undefined,
          author: entry.author?.trim() || undefined,
          changeCount: counts.get(version) ?? 0,
        });
      }
    }
  }
  for (const [version, changeCount] of counts) {
    if (!releases.has(version)) {
      releases.set(version, { version, changeCount });
    }
  }
  return [...releases.values()].sort((a, b) =>
    compareVersions(b.version, a.version),
  );
}

export function collectSystemHistories(
  systems: SpaceSystem[],
): SystemHistory[] {
  return systems
    .filter(
      (system) =>
        (system.history?.length ?? 0) > 0 || (system.authors?.length ?? 0) > 0,
    )
    .map((system) => ({
      name: system.name,
      qualifiedName: system.qualifiedName,
      version: system.version,
      authors: system.authors ?? [],
      history: [...(system.history ?? [])].sort((a, b) =>
        compareVersions(b.version, a.version),
      ),
    }));
}

/** A value of a field as text; an absent value reads "not set". */
export function describeValue(value: unknown): string {
  if (value === null || value === undefined || value === '') {
    return 'not set';
  }
  if (Array.isArray(value)) {
    return value.length ? value.map(String).join(', ') : 'none';
  }
  if (typeof value === 'object') {
    return JSON.stringify(value);
  }
  return String(value);
}

export interface ListDifference {
  added: string[];
  removed: string[];
  reordered: boolean;
}

/** For a field that holds a list: what came, what went, and whether the rest moved. */
export function listDifference(field: FieldChange): ListDifference | null {
  if (!Array.isArray(field.old) && !Array.isArray(field.new)) {
    return null;
  }
  const before = (Array.isArray(field.old) ? field.old : []).map(String);
  const after = (Array.isArray(field.new) ? field.new : []).map(String);
  const keptBefore = before.filter((entry) => after.includes(entry));
  const keptAfter = after.filter((entry) => before.includes(entry));
  return {
    added: after.filter((entry) => !before.includes(entry)),
    removed: before.filter((entry) => !after.includes(entry)),
    reordered: keptBefore.join('\u0000') !== keptAfter.join('\u0000'),
  };
}

export interface ChangeFilter {
  version: string | null;
  system: string;
  kind: string;
  change: string;
  query: string;
}

function searchText(change: Change): string {
  const parts = [change.name, change.was, change.system, change.by];
  for (const field of change.fields) {
    parts.push(field.path, describeValue(field.old), describeValue(field.new));
  }
  return parts.filter(Boolean).join('\n').toLowerCase();
}

/**
 * Changes of one release that match the filters. Every word of the query
 * has to occur somewhere in the name, the space system, the author, a
 * changed field or one of its values.
 */
export function filterChanges(
  changes: Change[],
  filter: ChangeFilter,
  ignore: Array<'system' | 'kind' | 'change'> = [],
): Change[] {
  const words = filter.query.toLowerCase().split(/\s+/).filter(Boolean);
  return changes.filter((change) => {
    if (
      filter.version !== null &&
      normalizeVersion(change.release) !== filter.version
    ) {
      return false;
    }
    if (
      !ignore.includes('system') &&
      filter.system &&
      change.systemQualifiedName !== filter.system
    ) {
      return false;
    }
    if (
      !ignore.includes('kind') &&
      filter.kind &&
      change.kind !== filter.kind
    ) {
      return false;
    }
    if (
      !ignore.includes('change') &&
      filter.change &&
      change.change !== filter.change
    ) {
      return false;
    }
    if (words.length) {
      const text = searchText(change);
      return words.every((word) => text.includes(word));
    }
    return true;
  });
}

export function countBy(
  changes: Change[],
  key: (change: Change) => string,
): { [value: string]: number } {
  const counts: { [value: string]: number } = {};
  for (const change of changes) {
    const value = key(change);
    counts[value] = (counts[value] ?? 0) + 1;
  }
  return counts;
}

/** "type.unit, description and 2 more": the changed fields of an item on one line. */
export function changedPaths(change: Change, limit = 3): string {
  const paths = change.fields.map((field) => field.path);
  if (paths.length <= limit) {
    return paths.join(', ');
  }
  return `${paths.slice(0, limit).join(', ')} and ${paths.length - limit} more`;
}
