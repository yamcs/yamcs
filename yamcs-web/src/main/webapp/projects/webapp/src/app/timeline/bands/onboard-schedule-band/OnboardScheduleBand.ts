import { Item, TimeRange } from '@fqqb/timeline';
import {
  AuthService,
  Formatter,
  MessageService,
  OnboardScheduler,
  ScheduleEntriesSubscription,
  ScheduleEntry,
  TimelineBand,
  utils,
  YamcsService,
  YaTooltip,
} from '@yamcs/webapp-sdk';
import {
  effectiveOptions,
  stateColors,
} from '../../../commanding/onboard-schedule/entry-info';
import { TimelineComponent } from '../../timeline.component';
import { BandBase } from '../BandBase';

/**
 * Shows the entries of an on-board scheduler at their release time, colored by
 * their on-board state. Read-only: clicking an entry opens it on the on-board
 * schedule page.
 */
export class OnboardScheduleBand extends BandBase {
  private schedulerName: string;
  private scheduler: OnboardScheduler | null = null;

  /** Entries released in the loaded range */
  private entriesById = new Map<string, ScheduleEntry>();
  private loadRange?: TimeRange;

  /** Identifies the latest load, to ignore the response of older ones */
  private loadCount = 0;
  /** Changes received during a load: more recent than its response */
  private changedDuringLoad = new Map<string, ScheduleEntry>();

  private mayRead: boolean;
  private disconnected = false;
  private subscription?: ScheduleEntriesSubscription;

  constructor(
    chart: TimelineComponent,
    bandInfo: TimelineBand,
    private yamcs: YamcsService,
    private messageService: MessageService,
    private formatter: Formatter,
    private tooltipInstance: YaTooltip,
    authService: AuthService,
    onEntryClick: (entry: ScheduleEntry) => void,
  ) {
    super(chart, bandInfo);
    this.paddingBottom = 7;
    this.paddingTop = 7;
    this.lineSpacing = 2;
    this.itemHeight = 20;
    this.schedulerName = bandInfo.properties?.['scheduler'] ?? '';

    this.mayRead = authService
      .getUser()!
      .hasSystemPrivilege('ReadOnboardSchedule');
    if (!this.mayRead) {
      this.label = `${bandInfo.name} (no access)`;
      return;
    }

    this.addItemClickListener((evt) => onEntryClick(evt.item.data.entry));
    this.addItemMouseMoveListener((evt) => {
      this.tooltipInstance.show(
        this.describe(evt.item.data.entry),
        evt.clientX,
        evt.clientY,
      );
    });
    this.addItemMouseLeaveListener(() => this.tooltipInstance.hide());

    const instance = yamcs.instance!;
    yamcs.yamcsClient
      .getOnboardScheduler(instance, this.schedulerName)
      .then((scheduler) => {
        if (this.disconnected) {
          return;
        }
        this.scheduler = scheduler;
        this.subscription = yamcs.yamcsClient.createScheduleEntriesSubscription(
          { instance, scheduler: scheduler.name },
          (entry) => this.onEntryChange(entry),
        );
        // changes before the subscription are only seen by a new load
        if (this.loadRange) {
          this.load(this.loadRange);
        }
      })
      .catch((err) => messageService.showError(err));
  }

  override async refreshData(loadRange: TimeRange): Promise<void> {
    this.loadRange = loadRange;
    if (this.scheduler) {
      await this.load(loadRange);
    }
  }

  private async load(range: TimeRange) {
    const loadId = ++this.loadCount;
    this.changedDuringLoad.clear();
    try {
      const entries = await this.yamcs.yamcsClient.getScheduleEntries(
        this.yamcs.instance!,
        this.schedulerName,
        {
          start: new Date(range.start).toISOString(),
          stop: new Date(range.stop).toISOString(),
        },
      );
      if (loadId !== this.loadCount || this.disconnected) {
        return;
      }
      this.entriesById.clear();
      for (const entry of [...entries, ...this.changedDuringLoad.values()]) {
        this.putEntry(entry);
      }
      this.updateItems();
    } catch (err: any) {
      if (!this.disconnected) {
        this.messageService.showError(err);
      }
    }
  }

  private onEntryChange(entry: ScheduleEntry) {
    this.changedDuringLoad.set(entry.id, entry);
    this.putEntry(entry);
    this.updateItems();
  }

  private putEntry(entry: ScheduleEntry) {
    const time = utils.toDate(entry.releaseTime).getTime();
    const { start, stop } = this.loadRange!;
    if (entry.intent !== 'DELETED' && time >= start && time < stop) {
      this.entriesById.set(entry.id, entry);
    } else {
      this.entriesById.delete(entry.id);
    }
  }

  private updateItems() {
    this.items = [...this.entriesById.values()].map((e) => this.toItem(e));
  }

  private toItem(entry: ScheduleEntry): Item {
    const { background, foreground } = stateColors(entry.state);
    const item: Item = {
      id: entry.id,
      start: utils.toDate(entry.releaseTime).getTime(),
      label: entry.command,
      background,
      borderColor: foreground,
      borderWidth: 1,
      data: { entry },
    };
    if (entry.intent === 'DELETE_PENDING') {
      // '80': half transparent
      item.background = background + '80';
      item.borderColor = foreground + '80';
      item.borderDash = [2, 2];
      item.textColor = '#33333380';
    }
    return item;
  }

  /** Tooltip content (HTML) */
  private describe(entry: ScheduleEntry) {
    const lines = [
      `<strong>${escapeHtml(entry.command)}</strong>`,
      `Release time: ${this.formatter.formatDateTime(entry.releaseTime, true)}`,
      `State: ${entry.state}`,
    ];
    if (entry.stateMessage) {
      lines.push(escapeHtml(entry.stateMessage));
    }
    if (entry.intent === 'DELETE_PENDING') {
      lines.push('Will be removed from the on-board schedule at the next sync');
    }
    for (const opt of effectiveOptions(this.scheduler, entry)) {
      lines.push(`${escapeHtml(opt.name)}: ${escapeHtml(opt.value)}`);
    }
    if (entry.description) {
      lines.push(escapeHtml(entry.description));
    }
    return lines.join('<br>');
  }

  override disconnectedCallback(): void {
    super.disconnectedCallback();
    this.disconnected = true;
    this.subscription?.cancel();
  }
}

function escapeHtml(text: string) {
  return text
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;');
}
