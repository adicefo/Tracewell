import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { LogQuery } from './log-filters';
import { LogService, PAGE_SIZE } from './log.service';

describe('LogService', () => {
  let service: LogService;
  let http: HttpTestingController;

  const noFilters: LogQuery = {
    from: null,
    to: null,
    levels: [],
    service: null,
    q: null,
    prop: null,
  };

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(LogService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('sends only the limit when no filter is set', () => {
    service.find('p1', noFilters).subscribe();

    const request = http.expectOne((r) => r.url === '/api/projects/p1/logs');
    expect(request.request.params.keys()).toEqual(['limit']);
    expect(request.request.params.get('limit')).toBe(String(PAGE_SIZE));
    request.flush({ items: [], nextCursor: null });
  });

  it('sends every filter and the cursor', () => {
    service
      .find(
        'p1',
        {
          from: '2026-12-24T10:00:00.000Z',
          to: '2026-12-24T11:00:00.000Z',
          levels: ['WARN', 'ERROR'],
          service: 'checkout',
          q: 'timeout',
          prop: 'region=eu',
        },
        'cursor-1',
      )
      .subscribe();

    const request = http.expectOne((r) => r.url === '/api/projects/p1/logs');
    const params = request.request.params;
    expect(params.get('from')).toBe('2026-12-24T10:00:00.000Z');
    expect(params.get('to')).toBe('2026-12-24T11:00:00.000Z');
    expect(params.get('level')).toBe('WARN,ERROR');
    expect(params.get('service')).toBe('checkout');
    expect(params.get('q')).toBe('timeout');
    expect(params.get('prop')).toBe('region=eu');
    expect(params.get('cursor')).toBe('cursor-1');
    request.flush({ items: [], nextCursor: null });
  });

  it('encodes + and = so the backend sees them unchanged', () => {
    service.find('p1', { ...noFilters, q: 'c++', prop: 'tz=+01:00' }).subscribe();

    const request = http.expectOne((r) => r.url === '/api/projects/p1/logs');
    expect(request.request.urlWithParams).toContain('q=c%2B%2B');
    expect(request.request.urlWithParams).toContain('prop=tz%3D%2B01%3A00');
    request.flush({ items: [], nextCursor: null });
  });
});
