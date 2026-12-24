import { EntryState, OnboardScheduler, ScheduleEntry } from '@yamcs/webapp-sdk';

export interface StateColors {
  background: string;
  foreground: string;
}

const OK: StateColors = { background: '#d4edda', foreground: '#155724' };
const ERROR: StateColors = { background: '#f8d7da', foreground: '#721c24' };
const WARNING: StateColors = { background: '#fff3cd', foreground: '#856404' };
const PROGRESS: StateColors = { background: '#d1ecf1', foreground: '#0c5460' };
const NEUTRAL: StateColors = { background: '#e2e3e5', foreground: '#383d41' };

/** Colors of an on-board state, the same wherever schedule entries are shown */
export function stateColors(state: EntryState): StateColors {
  switch (state) {
    case 'COMPLETED':
      return OK;
    case 'FAILED':
    case 'MISSED':
      return ERROR;
    case 'UNKNOWN':
    case 'SKIPPED':
      return WARNING;
    case 'ONBOARD':
    case 'RELEASED':
    case 'STARTED':
      return PROGRESS;
    default:
      return NEUTRAL;
  }
}

export interface EffectiveOption {
  name: string;
  value: string;
  isDefault: boolean;
}

/** Options of an entry with their effective values, defaults included */
export function effectiveOptions(
  scheduler: OnboardScheduler | null,
  entry: ScheduleEntry,
): EffectiveOption[] {
  const result: EffectiveOption[] = [];
  const declared = new Set<string>();
  for (const opt of scheduler?.entryOptions || []) {
    declared.add(opt.name);
    const own = entry.options?.[opt.name];
    if (own !== undefined && own !== null) {
      result.push({ name: opt.name, value: formatValue(own), isDefault: false });
    } else if (opt.defaultValue !== undefined && opt.defaultValue !== null) {
      result.push({ name: opt.name, value: formatValue(opt.defaultValue), isDefault: true });
    }
  }
  for (const [name, value] of Object.entries(entry.options || {})) {
    if (!declared.has(name)) {
      result.push({ name, value: formatValue(value), isDefault: false });
    }
  }
  return result;
}

export function formatValue(value: any): string {
  if (value === null || value === undefined) {
    return '';
  }
  return typeof value === 'object' ? JSON.stringify(value) : String(value);
}
