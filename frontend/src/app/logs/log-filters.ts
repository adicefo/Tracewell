import { Params } from '@angular/router';

/**
 * Explorer filter logic, kept free of Angular components so it can be unit tested.
 *
 * The URL query string is the source of truth for filters: reload, back/forward and shared links
 * all show the same view. Three shapes are involved:
 * - {@link LogFilters}: what the URL says (relative ranges stay relative, e.g. "last 24h").
 * - {@link LogFilterForm}: what the form edits (custom dates as `datetime-local` strings, local time).
 * - {@link LogQuery}: what is sent to the API (absolute UTC instants, resolved once per search so
 *   that "load more" keeps paging through the same window).
 */

export const LEVELS = ['TRACE', 'DEBUG', 'INFO', 'WARN', 'ERROR', 'FATAL'] as const;
export type Level = (typeof LEVELS)[number];

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

export const TIME_RANGES = [
  { key: '15m', label: 'Last 15 minutes', ms: 15 * MINUTE },
  { key: '1h', label: 'Last hour', ms: HOUR },
  { key: '24h', label: 'Last 24 hours', ms: DAY },
  { key: '7d', label: 'Last 7 days', ms: 7 * DAY },
  { key: '30d', label: 'Last 30 days', ms: 30 * DAY },
  { key: 'all', label: 'All time', ms: null },
  { key: 'custom', label: 'Custom range', ms: null },
] as const;
export type TimeRange = (typeof TIME_RANGES)[number]['key'];
export const DEFAULT_RANGE: TimeRange = '24h';

export interface LogFilters {
  range: TimeRange;
  /** ISO-8601 UTC, only used when `range` is `custom`. */
  from: string | null;
  to: string | null;
  levels: Level[];
  service: string;
  q: string;
  /** One custom property as `key=value`. */
  prop: string;
}

export interface LogFilterForm {
  range: TimeRange;
  /** `datetime-local` values (`YYYY-MM-DDTHH:mm`, browser time zone), or empty. */
  from: string;
  to: string;
  levels: Level[];
  service: string;
  q: string;
  prop: string;
}

export interface LogQuery {
  from: string | null;
  to: string | null;
  levels: Level[];
  service: string | null;
  q: string | null;
  prop: string | null;
}

export const DEFAULT_FILTERS: LogFilters = {
  range: DEFAULT_RANGE,
  from: null,
  to: null,
  levels: [],
  service: '',
  q: '',
  prop: '',
};

/** Lenient: anything unknown or malformed in a hand-edited URL falls back to the default. */
export function filtersFromParams(params: Params): LogFilters {
  const from = isoOrNull(first(params['from']));
  const to = isoOrNull(first(params['to']));
  const rangeParam = first(params['range']);
  const range: TimeRange = isTimeRange(rangeParam)
    ? rangeParam
    : from || to
      ? 'custom'
      : DEFAULT_RANGE;
  return {
    range,
    from: range === 'custom' ? from : null,
    to: range === 'custom' ? to : null,
    levels: parseLevels(params['level']),
    service: first(params['service'])?.trim() ?? '',
    q: first(params['q'])?.trim() ?? '',
    prop: first(params['prop'])?.trim() ?? '',
  };
}

/** Only non-default values end up in the URL, so the plain explorer link stays short. */
export function filtersToParams(filters: LogFilters): Params {
  const params: Params = {};
  if (filters.range !== DEFAULT_RANGE) params['range'] = filters.range;
  if (filters.range === 'custom') {
    if (filters.from) params['from'] = filters.from;
    if (filters.to) params['to'] = filters.to;
  }
  if (filters.levels.length) params['level'] = sortLevels(filters.levels).join(',');
  if (filters.service.trim()) params['service'] = filters.service.trim();
  if (filters.q.trim()) params['q'] = filters.q.trim();
  if (filters.prop.trim()) params['prop'] = filters.prop.trim();
  return params;
}

/** Resolves a relative range against `now`. */
export function toLogQuery(filters: LogFilters, now: Date): LogQuery {
  const preset = TIME_RANGES.find((r) => r.key === filters.range);
  let from: string | null = null;
  let to: string | null = null;
  if (filters.range === 'custom') {
    from = filters.from;
    to = filters.to;
  } else if (preset?.ms) {
    from = new Date(now.getTime() - preset.ms).toISOString();
  }
  return {
    from,
    to,
    levels: sortLevels(filters.levels),
    service: blankToNull(filters.service),
    q: blankToNull(filters.q),
    prop: blankToNull(filters.prop),
  };
}

/** Field -> message, using the backend's rules so most mistakes never cost a request. */
export function validateFilters(filters: LogFilters): Record<string, string> {
  const errors: Record<string, string> = {};
  const prop = filters.prop.trim();
  if (prop) {
    const separator = prop.indexOf('=');
    if (separator < 0 || !prop.substring(0, separator).trim()) {
      errors['prop'] = 'Use the form key=value';
    }
  }
  if (filters.range === 'custom' && filters.from && filters.to && filters.from >= filters.to) {
    errors['to'] = 'Must be after the start';
  }
  return errors;
}

export function hasNarrowingFilters(filters: LogFilters): boolean {
  return (
    filters.levels.length > 0 ||
    !!filters.service.trim() ||
    !!filters.q.trim() ||
    !!filters.prop.trim()
  );
}

export function toFormValue(filters: LogFilters): LogFilterForm {
  return {
    range: filters.range,
    from: filters.from ? toDateTimeLocal(filters.from) : '',
    to: filters.to ? toDateTimeLocal(filters.to) : '',
    levels: [...filters.levels],
    service: filters.service,
    q: filters.q,
    prop: filters.prop,
  };
}

export function fromFormValue(form: LogFilterForm): LogFilters {
  const custom = form.range === 'custom';
  return {
    range: form.range,
    from: custom ? fromDateTimeLocal(form.from) : null,
    to: custom ? fromDateTimeLocal(form.to) : null,
    levels: sortLevels(form.levels.filter(isLevel)),
    service: form.service.trim(),
    q: form.q.trim(),
    prop: form.prop.trim(),
  };
}

/** ISO instant -> `YYYY-MM-DDTHH:mm` in the browser's time zone. */
export function toDateTimeLocal(iso: string): string {
  const date = new Date(iso);
  const pad = (n: number) => String(n).padStart(2, '0');
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}`
  );
}

/** `datetime-local` value (browser time zone) -> ISO instant, or null when empty or invalid. */
export function fromDateTimeLocal(value: string): string | null {
  if (!value) {
    return null;
  }
  // Without a zone designator, Date parses date-time strings as local time.
  const time = new Date(value).getTime();
  return Number.isNaN(time) ? null : new Date(time).toISOString();
}

/** A `level` query parameter (comma-separated, any case); unknown levels are left out. */
export function parseLevels(value: unknown): Level[] {
  const raw = Array.isArray(value) ? value : [value];
  const levels = raw
    .filter((v): v is string => typeof v === 'string')
    .flatMap((v) => v.split(','))
    .map((v) => v.trim().toUpperCase())
    .filter(isLevel);
  return sortLevels(levels);
}

/** Severity order, no duplicates: `ERROR,INFO,ERROR` and `INFO,ERROR` are the same filter. */
function sortLevels(levels: readonly Level[]): Level[] {
  return LEVELS.filter((level) => levels.includes(level));
}

function isLevel(value: string): value is Level {
  return (LEVELS as readonly string[]).includes(value);
}

function isTimeRange(value: string | undefined): value is TimeRange {
  return TIME_RANGES.some((r) => r.key === value);
}

function first(value: unknown): string | undefined {
  const v = Array.isArray(value) ? value[0] : value;
  return typeof v === 'string' ? v : undefined;
}

function isoOrNull(value: string | undefined): string | null {
  if (!value) {
    return null;
  }
  const time = Date.parse(value);
  return Number.isNaN(time) ? null : new Date(time).toISOString();
}

function blankToNull(value: string): string | null {
  const trimmed = value.trim();
  return trimmed ? trimmed : null;
}
