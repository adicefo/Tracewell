import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { PAGE_SIZE } from '../logs/log.service';
import { ErrorGroupService } from './error-group.service';

describe('ErrorGroupService', () => {
  let service: ErrorGroupService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(ErrorGroupService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('lists groups with the page size and no cursor on the first page', () => {
    service.list('p1').subscribe();

    const request = http.expectOne((r) => r.url === '/api/projects/p1/error-groups');
    expect(request.request.params.keys()).toEqual(['limit']);
    expect(request.request.params.get('limit')).toBe(String(PAGE_SIZE));
    request.flush({ items: [], nextCursor: null });
  });

  it('sends the cursor for the next page', () => {
    service.list('p1', 'cursor-2').subscribe();

    const request = http.expectOne((r) => r.url === '/api/projects/p1/error-groups');
    expect(request.request.params.get('cursor')).toBe('cursor-2');
    request.flush({ items: [], nextCursor: null });
  });

  it("fetches a group's entries by project and group id", () => {
    let received: unknown;
    service.logs('p1', 'g/1', 'cursor-3').subscribe((page) => (received = page));

    const request = http.expectOne((r) => r.url === '/api/projects/p1/error-groups/g%2F1/logs');
    expect(request.request.params.get('cursor')).toBe('cursor-3');
    const page = { group: { id: 'g/1' }, items: [], nextCursor: null };
    request.flush(page);
    expect(received).toEqual(page);
  });
});
