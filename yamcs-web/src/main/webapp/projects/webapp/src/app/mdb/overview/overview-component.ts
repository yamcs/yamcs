import {
  ChangeDetectionStrategy,
  Component,
  computed,
  signal,
} from '@angular/core';

import { Title } from '@angular/platform-browser';

import {
  MissionDatabase,
  WebappSdkModule,
  YamcsService,
} from '@yamcs/webapp-sdk';

import {
  CHANGE_MARKS,
  Change,
  ChangeFilter,
  ChangeKind,
  FieldChange,
  KIND_LABELS,
  changedPaths,
  collectChanges,
  collectReleases,
  collectSystemHistories,
  countBy,
  describeValue,
  filterChanges,
  flattenSystems,
  listDifference,
} from './changelog';

const PAGE_SIZE = 100;

@Component({
  selector: 'app-mdb-overview',
  templateUrl: './overview-component.html',
  styleUrls: ['./overview-component.css'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [WebappSdkModule],
})
export class OverviewComponent {
  readonly changeKinds: ChangeKind[] = ['added', 'modified', 'removed'];
  readonly kindLabels = KIND_LABELS;
  readonly changeMarks = CHANGE_MARKS;

  mdb = signal<MissionDatabase | null>(null);
  loadError = signal<string | null>(null);

  // Filters of the changelog. An empty string means "all".
  selectedVersion = signal<string | null>(null);
  systemFilter = signal('');
  kindFilter = signal('');
  changeFilter = signal('');
  query = signal('');
  shown = signal(PAGE_SIZE);
  opened = signal<ReadonlySet<string>>(new Set<string>());

  systems = computed(() => flattenSystems(this.mdb()?.spaceSystems ?? []));
  private collected = computed(() => collectChanges(this.systems()));
  changes = computed(() => this.collected().changes);
  plainNotes = computed(() => this.collected().plainNotes);
  releases = computed(() => collectReleases(this.systems(), this.changes()));
  systemHistories = computed(() => collectSystemHistories(this.systems()));

  /** The release whose changes are listed: the chosen one, else the newest. */
  activeVersion = computed(() => {
    const releases = this.releases();
    const chosen = this.selectedVersion();
    if (chosen !== null && releases.some((r) => r.version === chosen)) {
      return chosen;
    }
    return releases.length ? releases[0].version : null;
  });

  private filter = computed<ChangeFilter>(() => ({
    version: this.activeVersion(),
    system: this.systemFilter(),
    kind: this.kindFilter(),
    change: this.changeFilter(),
    query: this.query(),
  }));

  filtered = computed(() => filterChanges(this.changes(), this.filter()));
  visible = computed(() => this.filtered().slice(0, this.shown()));

  // Each set of counts leaves its own filter out, so the options of a
  // filter show what choosing them would give.
  systemCounts = computed(() =>
    countBy(
      filterChanges(this.changes(), this.filter(), ['system']),
      (change) => change.systemQualifiedName,
    ),
  );
  kindCounts = computed(() =>
    countBy(
      filterChanges(this.changes(), this.filter(), ['kind']),
      (change) => change.kind,
    ),
  );
  changeCounts = computed(() =>
    countBy(
      filterChanges(this.changes(), this.filter(), ['change']),
      (change) => change.change,
    ),
  );

  /** Space systems that have at least one change in the active release. */
  systemOptions = computed(() => {
    const version = this.activeVersion();
    const seen = new Map<string, string>();
    for (const change of filterChanges(this.changes(), {
      version,
      system: '',
      kind: '',
      change: '',
      query: '',
    })) {
      seen.set(change.systemQualifiedName, change.system);
    }
    return [...seen.entries()]
      .map(([qualifiedName, name]) => ({ qualifiedName, name }))
      .sort((a, b) => a.name.localeCompare(b.name));
  });

  kindOptions = computed(() => {
    const kinds = new Set(this.changes().map((change) => change.kind));
    return [...kinds].sort();
  });

  constructor(
    readonly yamcs: YamcsService,
    title: Title,
  ) {
    title.setTitle('Mission database');
    this.yamcs.yamcsClient
      .getMissionDatabase(this.yamcs.instance!)
      .then((mdb) => this.mdb.set(mdb))
      .catch((err) =>
        this.loadError.set(
          err?.message ?? 'The mission database could not be loaded',
        ),
      );
  }

  selectRelease(version: string) {
    this.selectedVersion.set(version);
    this.systemFilter.set('');
    this.resetPaging();
  }

  setSystem(value: string) {
    this.systemFilter.set(value);
    this.resetPaging();
  }

  setKind(value: string) {
    this.kindFilter.set(value);
    this.resetPaging();
  }

  toggleChange(value: string) {
    this.changeFilter.set(this.changeFilter() === value ? '' : value);
    this.resetPaging();
  }

  setQuery(value: string) {
    this.query.set(value);
    this.resetPaging();
  }

  clearFilters() {
    this.systemFilter.set('');
    this.kindFilter.set('');
    this.changeFilter.set('');
    this.query.set('');
    this.resetPaging();
  }

  showMore() {
    this.shown.set(this.shown() + PAGE_SIZE);
  }

  private resetPaging() {
    this.shown.set(PAGE_SIZE);
  }

  isOpen(change: Change): boolean {
    return this.opened().has(change.id);
  }

  toggle(change: Change) {
    if (change.fields.length === 0) {
      return;
    }
    const next = new Set(this.opened());
    if (next.has(change.id)) {
      next.delete(change.id);
    } else {
      next.add(change.id);
    }
    this.opened.set(next);
  }

  kindLabel(kind: string): string {
    return this.kindLabels[kind] ?? kind;
  }

  paths(change: Change): string {
    return changedPaths(change);
  }

  value(value: unknown): string {
    return describeValue(value);
  }

  isUnset(value: unknown): boolean {
    return value === null || value === undefined || value === '';
  }

  listOf(field: FieldChange) {
    return listDifference(field);
  }

  /** Parameters sit in the space system that carries the note, under their own name. */
  parameterLink(change: Change): string | null {
    if (change.kind !== 'parameter' || change.change === 'removed') {
      return null;
    }
    return `${change.systemQualifiedName}/${change.name}`;
  }

  day(timestamp: string | undefined): string {
    return timestamp ? timestamp.substring(0, 10) : '';
  }

  /* -------------------------------
   Message helpers
  --------------------------------*/

  hasUrl(message: string | undefined): boolean {
    return !!message && message.includes('http');
  }

  extractUrl(message: string): string | null {
    const match = message.match(/https?:\/\/\S+/);
    return match?.[0] ?? null;
  }

  extractText(message: string): string {
    return message.replace(/https?:\/\/\S+/, '').trim();
  }
}
