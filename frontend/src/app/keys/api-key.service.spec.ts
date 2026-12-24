import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ApiKeyService, CreatedApiKey } from './api-key.service';

describe('ApiKeyService', () => {
  let service: ApiKeyService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(ApiKeyService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('lists the keys of a project', () => {
    service.list('p1').subscribe();

    http.expectOne({ method: 'GET', url: '/api/projects/p1/keys' }).flush([]);
  });

  it('creates a key and returns the full key once', () => {
    let created: CreatedApiKey | undefined;
    service.create('p1', 'production').subscribe((key) => (created = key));

    const request = http.expectOne({ method: 'POST', url: '/api/projects/p1/keys' });
    expect(request.request.body).toEqual({ name: 'production' });
    request.flush({
      id: 'k1',
      name: 'production',
      prefix: 'tw_abcdefghi',
      key: 'tw_abcdefghijklmnop',
      createdAt: '2026-12-24T10:00:00Z',
    });

    expect(created?.key).toBe('tw_abcdefghijklmnop');
  });

  it('revokes a key', () => {
    service.revoke('p1', 'k1').subscribe();

    http
      .expectOne({ method: 'DELETE', url: '/api/projects/p1/keys/k1' })
      .flush(null, { status: 204, statusText: 'No Content' });
  });

  it('passes errors on to the caller', () => {
    let status = 0;
    service.create('p1', '').subscribe({ error: (e: { status: number }) => (status = e.status) });

    http
      .expectOne('/api/projects/p1/keys')
      .flush({ errors: { name: 'must not be blank' } }, { status: 400, statusText: 'Bad Request' });

    expect(status).toBe(400);
  });
});
