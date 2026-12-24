import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { of } from 'rxjs';
import { ApiKeysPage } from './api-keys-page';

describe('ApiKeysPage creating a key', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<ApiKeysPage>;
  let dialogResult = true;
  const created = {
    id: 'k1',
    name: 'prod',
    prefix: 'tw_abcdefghi',
    key: 'tw_abcdefghijklmnop',
    createdAt: '2026-12-24T10:00:00Z',
  };

  async function createKeyAndCloseDialogWith(confirmed: boolean) {
    dialogResult = confirmed;
    fixture = TestBed.createComponent(ApiKeysPage);
    fixture.componentRef.setInput('projectId', 'p1');
    await fixture.whenStable();
    http.expectOne('/api/projects/p1/keys').flush([]);
    await fixture.whenStable();

    const root = fixture.nativeElement as HTMLElement;
    const input = root.querySelector<HTMLInputElement>('input')!;
    input.value = 'prod';
    input.dispatchEvent(new Event('input'));
    root.querySelector('form')!.dispatchEvent(new Event('submit'));
    http.expectOne({ method: 'POST', url: '/api/projects/p1/keys' }).flush(created);
    await fixture.whenStable();
    return root;
  }

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatDialog, useValue: { open: () => ({ afterClosed: () => of(dialogResult) }) } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('lists the key only after the user confirms they copied it', async () => {
    const root = await createKeyAndCloseDialogWith(true);

    http.expectNone({ method: 'DELETE' });
    expect(root.textContent).toContain('prod');
    expect(root.textContent).toContain('tw_abcdefghi');
    expect(root.textContent).not.toContain('tw_abcdefghijklmnop');
  });

  it('revokes the new key and keeps it out of the list when the user closes with X', async () => {
    const root = await createKeyAndCloseDialogWith(false);

    http
      .expectOne({ method: 'DELETE', url: '/api/projects/p1/keys/k1' })
      .flush(null, { status: 204, statusText: 'No Content' });
    await fixture.whenStable();

    expect(root.querySelector('table')).toBeNull();
  });

  it('lists the key for manual revocation when discarding it fails', async () => {
    const root = await createKeyAndCloseDialogWith(false);

    http
      .expectOne({ method: 'DELETE', url: '/api/projects/p1/keys/k1' })
      .flush({}, { status: 500, statusText: 'Server Error' });
    await fixture.whenStable();

    expect(root.querySelector('table')).not.toBeNull();
    expect(root.textContent).toContain('tw_abcdefghi');
  });
});
