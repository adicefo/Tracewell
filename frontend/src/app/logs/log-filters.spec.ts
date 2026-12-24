import {
  DEFAULT_FILTERS,
  LogFilters,
  filtersFromParams,
  filtersToParams,
  fromDateTimeLocal,
  fromFormValue,
  hasNarrowingFilters,
  toDateTimeLocal,
  toFormValue,
  toLogQuery,
  validateFilters,
} from './log-filters';

describe('log filters', () => {
  describe('filtersFromParams', () => {
    it('uses the defaults for an empty query string', () => {
      expect(filtersFromParams({})).toEqual(DEFAULT_FILTERS);
    });

    it('reads every filter', () => {
      expect(
        filtersFromParams({
          range: '1h',
          level: 'error,WARN',
          service: ' checkout ',
          q: 'timeout',
          prop: 'region=eu',
        }),
      ).toEqual({
        range: '1h',
        from: null,
        to: null,
        levels: ['WARN', 'ERROR'],
        service: 'checkout',
        q: 'timeout',
        prop: 'region=eu',
      });
    });

    it('accepts repeated level parameters and drops unknown or duplicate levels', () => {
      expect(filtersFromParams({ level: ['ERROR', 'nope', 'info,ERROR'] }).levels).toEqual([
        'INFO',
        'ERROR',
      ]);
    });

    it('treats from/to without a range as a custom range and normalizes them', () => {
      const filters = filtersFromParams({ from: '2026-12-24T10:00:00Z' });

      expect(filters.range).toBe('custom');
      expect(filters.from).toBe('2026-12-24T10:00:00.000Z');
      expect(filters.to).toBeNull();
    });

    it('ignores from/to for preset ranges, and invalid values', () => {
      expect(filtersFromParams({ range: '1h', from: '2026-12-24T10:00:00Z' }).from).toBeNull();
      expect(filtersFromParams({ range: 'custom', from: 'yesterday' }).from).toBeNull();
      expect(filtersFromParams({ range: 'forever' }).range).toBe('24h');
    });
  });

  describe('filtersToParams', () => {
    it('leaves defaults out of the URL', () => {
      expect(filtersToParams(DEFAULT_FILTERS)).toEqual({});
    });

    it('round-trips through the URL', () => {
      const filters: LogFilters = {
        range: 'custom',
        from: '2026-12-24T10:00:00.000Z',
        to: '2026-12-24T11:00:00.000Z',
        levels: ['ERROR', 'FATAL'],
        service: 'checkout',
        q: '"connection reset" -retry',
        prop: 'url=https://x.test/?a=b',
      };

      expect(filtersFromParams(filtersToParams(filters))).toEqual(filters);
    });

    it('drops from/to unless the range is custom', () => {
      expect(
        filtersToParams({ ...DEFAULT_FILTERS, range: '7d', from: '2026-12-24T10:00:00.000Z' }),
      ).toEqual({ range: '7d' });
    });
  });

  describe('toLogQuery', () => {
    const now = new Date('2026-12-24T12:00:00.000Z');

    it('resolves a preset range relative to now, open-ended', () => {
      const query = toLogQuery({ ...DEFAULT_FILTERS, range: '1h' }, now);

      expect(query.from).toBe('2026-12-24T11:00:00.000Z');
      expect(query.to).toBeNull();
    });

    it('sends no time bounds for "all time"', () => {
      const query = toLogQuery({ ...DEFAULT_FILTERS, range: 'all' }, now);

      expect(query.from).toBeNull();
      expect(query.to).toBeNull();
    });

    it('passes a custom range through', () => {
      const query = toLogQuery(
        { ...DEFAULT_FILTERS, range: 'custom', from: '2026-12-01T00:00:00.000Z', to: null },
        now,
      );

      expect(query.from).toBe('2026-12-01T00:00:00.000Z');
      expect(query.to).toBeNull();
    });

    it('turns blank text filters into absent ones', () => {
      const query = toLogQuery({ ...DEFAULT_FILTERS, service: '  ', q: '', prop: ' a=b ' }, now);

      expect(query.service).toBeNull();
      expect(query.q).toBeNull();
      expect(query.prop).toBe('a=b');
    });
  });

  describe('validateFilters', () => {
    it('accepts valid filters', () => {
      expect(validateFilters({ ...DEFAULT_FILTERS, prop: 'key=' })).toEqual({});
      expect(validateFilters({ ...DEFAULT_FILTERS, prop: 'a=b=c' })).toEqual({});
    });

    it.each(['region', '=eu', ' =eu'])('rejects the property filter %j', (prop) => {
      expect(validateFilters({ ...DEFAULT_FILTERS, prop })['prop']).toBe('Use the form key=value');
    });

    it('rejects a custom range that ends before it starts', () => {
      const errors = validateFilters({
        ...DEFAULT_FILTERS,
        range: 'custom',
        from: '2026-12-24T12:00:00.000Z',
        to: '2026-12-24T12:00:00.000Z',
      });

      expect(errors['to']).toBe('Must be after the start');
    });
  });

  it('knows when results are narrowed beyond the time range', () => {
    expect(hasNarrowingFilters({ ...DEFAULT_FILTERS, range: '1h' })).toBe(false);
    expect(hasNarrowingFilters({ ...DEFAULT_FILTERS, levels: ['ERROR'] })).toBe(true);
    expect(hasNarrowingFilters({ ...DEFAULT_FILTERS, q: 'x' })).toBe(true);
  });

  describe('form conversion', () => {
    it('converts datetime-local values in the browser time zone and back', () => {
      const iso = fromDateTimeLocal('2026-12-24T09:30');

      expect(iso).not.toBeNull();
      expect(new Date(iso!).getHours()).toBe(9);
      expect(toDateTimeLocal(iso!)).toBe('2026-12-24T09:30');
    });

    it('treats empty or invalid datetime-local values as absent', () => {
      expect(fromDateTimeLocal('')).toBeNull();
      expect(fromDateTimeLocal('not a date')).toBeNull();
    });

    it('round-trips filters through the form', () => {
      const filters: LogFilters = {
        ...DEFAULT_FILTERS,
        range: 'custom',
        from: fromDateTimeLocal('2026-12-24T09:30'),
        to: null,
        levels: ['WARN'],
        q: 'payment',
      };

      expect(fromFormValue(toFormValue(filters))).toEqual(filters);
    });

    it('drops custom dates from the form when a preset is chosen', () => {
      const form = {
        ...toFormValue(DEFAULT_FILTERS),
        range: '15m' as const,
        from: '2026-12-24T09:30',
      };

      expect(fromFormValue(form).from).toBeNull();
    });
  });
});
