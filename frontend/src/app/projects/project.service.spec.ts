import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Project, ProjectService } from './project.service';

describe('ProjectService', () => {
  let service: ProjectService;
  let http: HttpTestingController;

  const project: Project = { id: 'p1', name: 'Shop', createdAt: '2026-12-24T10:00:00Z' };

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(ProjectService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('lists projects', () => {
    let result: Project[] = [];
    service.list().subscribe((projects) => (result = projects));

    http.expectOne({ method: 'GET', url: '/api/projects' }).flush([project]);

    expect(result).toEqual([project]);
  });

  it('gets, creates and deletes a project', () => {
    service.get('p1').subscribe();
    http.expectOne({ method: 'GET', url: '/api/projects/p1' }).flush(project);

    service.create('Shop').subscribe();
    const create = http.expectOne({ method: 'POST', url: '/api/projects' });
    expect(create.request.body).toEqual({ name: 'Shop' });
    create.flush(project);

    service.delete('p1').subscribe();
    http
      .expectOne({ method: 'DELETE', url: '/api/projects/p1' })
      .flush(null, { status: 204, statusText: 'No Content' });
  });

  it('passes errors on to the caller', () => {
    let status = 0;
    service.get('p2').subscribe({ error: (e: { status: number }) => (status = e.status) });

    http
      .expectOne('/api/projects/p2')
      .flush({ detail: 'Project not found' }, { status: 404, statusText: 'Not Found' });

    expect(status).toBe(404);
  });
});
