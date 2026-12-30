import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { firstValueFrom, toArray } from 'rxjs';
import { AuthService } from '../core/auth/auth.service';
import { LiveTailMessage, LiveTailService } from './live-tail.service';

/** A streamed response whose body arrives in the given chunks. */
function streamResponse(chunks: string[]): Response {
  const encoder = new TextEncoder();
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      chunks.forEach((chunk) => controller.enqueue(encoder.encode(chunk)));
      controller.close();
    },
  });
  return new Response(body, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
}

function problemResponse(status: number, detail: string): Response {
  return new Response(JSON.stringify({ status, detail }), {
    status,
    headers: { 'Content-Type': 'application/problem+json' },
  });
}

const entryJson = (id: number, message: string) =>
  JSON.stringify({ id, level: 'INFO', message, properties: {} });

describe('LiveTailService', () => {
  let service: LiveTailService;
  let router: Router;
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    localStorage.setItem(
      'tracewell.session',
      JSON.stringify({ token: 'the-token', expiresAt: Date.now() + 60_000, email: 'a@b.c' }),
    );
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
    TestBed.configureTestingModule({ providers: [provideRouter([])] });
    service = TestBed.inject(LiveTailService);
    router = TestBed.inject(Router);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('sends the token in a header and the levels in the query string', async () => {
    fetchMock.mockResolvedValue(streamResponse([]));

    await firstValueFrom(service.stream('p 1', ['WARN', 'ERROR']).pipe(toArray()));

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/projects/p%201/logs/stream?level=WARN%2CERROR');
    expect((init.headers as Record<string, string>)['Authorization']).toBe('Bearer the-token');
    expect((init.headers as Record<string, string>)['Accept']).toBe('text/event-stream');
  });

  it('sends no level parameter for all levels', async () => {
    fetchMock.mockResolvedValue(streamResponse([]));

    await firstValueFrom(service.stream('p1', []).pipe(toArray()));

    expect(fetchMock.mock.calls[0][0]).toBe('/api/projects/p1/logs/stream');
  });

  it('emits open, then entries and dropped counts, and completes when the server ends the stream', async () => {
    const body =
      ':connected\n\n' +
      `event:log\nid:1\ndata:${entryJson(1, 'first')}\n\n` +
      `event:log\nid:2\ndata:${entryJson(2, 'second')}\n\n` +
      ':keepalive\n\nevent:dropped\ndata:{"count":7}\n\n';
    // Network chunks end anywhere, here in the middle of the second entry's JSON.
    const cut = body.indexOf('second') + 3;
    fetchMock.mockResolvedValue(streamResponse([body.slice(0, cut), body.slice(cut)]));

    const messages = await firstValueFrom(service.stream('p1', []).pipe(toArray()));

    expect(messages.map(summary)).toEqual(['open', 'log first', 'log second', 'dropped 7']);
  });

  it('skips events it cannot read instead of failing the stream', async () => {
    fetchMock.mockResolvedValue(
      streamResponse([
        'event:log\ndata:{not json\n\nevent:other\ndata:{}\n\n' +
          `event:log\ndata:${entryJson(3, 'ok')}\n\n`,
      ]),
    );

    const messages = await firstValueFrom(service.stream('p1', []).pipe(toArray()));

    expect(messages.map(summary)).toEqual(['open', 'log ok']);
  });

  it('fails with the problem details when the server refuses the stream', async () => {
    fetchMock.mockResolvedValue(problemResponse(429, 'Too many live tail streams are open'));

    const error = await firstValueFrom(service.stream('p1', [])).catch((e: unknown) => e);

    expect(error).toBeInstanceOf(HttpErrorResponse);
    expect((error as HttpErrorResponse).status).toBe(429);
    expect((error as HttpErrorResponse).error).toEqual({
      status: 429,
      detail: 'Too many live tail streams are open',
    });
  });

  it('fails with status 0 when the connection fails', async () => {
    fetchMock.mockRejectedValue(new TypeError('Failed to fetch'));

    const error = await firstValueFrom(service.stream('p1', [])).catch((e: unknown) => e);

    expect((error as HttpErrorResponse).status).toBe(0);
  });

  it('ends the session on 401', async () => {
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    fetchMock.mockResolvedValue(problemResponse(401, 'Unauthorized'));

    const error = await firstValueFrom(service.stream('p1', [])).catch((e: unknown) => e);

    expect((error as HttpErrorResponse).status).toBe(401);
    expect(localStorage.getItem('tracewell.session')).toBeNull();
    expect(navigate).toHaveBeenCalledWith(['/login'], expect.anything());
  });

  it('does not connect at all once the session has expired', async () => {
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    TestBed.inject(AuthService).logout();

    const error = await firstValueFrom(service.stream('p1', [])).catch((e: unknown) => e);

    expect((error as HttpErrorResponse).status).toBe(401);
    expect(fetchMock).not.toHaveBeenCalled();
    expect(navigate).toHaveBeenCalledWith(['/login'], expect.anything());
  });

  it('aborts the request when unsubscribed', async () => {
    let signal: AbortSignal | undefined;
    fetchMock.mockImplementation((_url: string, init: RequestInit) => {
      signal = init.signal ?? undefined;
      return new Promise<Response>(() => undefined);
    });

    const subscription = service.stream('p1', []).subscribe();
    await Promise.resolve();
    subscription.unsubscribe();

    expect(signal?.aborted).toBe(true);
  });
  it('decodes a multi-byte character that is split across two chunks', async () => {
    const bytes = new TextEncoder().encode(
      `event:log\ndata:${entryJson(1, 'caf\u00e9 \u{1F600}')}\n\n`,
    );
    // Cut inside the 4-byte emoji, the worst place.
    const cut = bytes.indexOf(0xf0) + 2;
    fetchMock.mockResolvedValue(bytesResponse([bytes.slice(0, cut), bytes.slice(cut)]));

    const messages = await firstValueFrom(service.stream('p1', []).pipe(toArray()));

    expect(messages.map(summary)).toEqual(['open', 'log caf\u00e9 \u{1F600}']);
  });

  it('treats a 200 response without a body as a failure of the connection', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));

    const error = await firstValueFrom(service.stream('p1', [])).catch((e: unknown) => e);

    // Not a 4xx, so the page retries it.
    expect(error).toBeInstanceOf(HttpErrorResponse);
    expect((error as HttpErrorResponse).status).toBe(200);
  });

  it('fails with the status and no body details when a 500 is not JSON', async () => {
    fetchMock.mockResolvedValue(new Response('<html>Bad gateway</html>', { status: 500 }));

    const error = await firstValueFrom(service.stream('p1', [])).catch((e: unknown) => e);

    expect((error as HttpErrorResponse).status).toBe(500);
    expect((error as HttpErrorResponse).error).toBeNull();
  });

  it('reports a connection that breaks while reading as status 0', async () => {
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new TextEncoder().encode(':connected\n\n'));
        controller.error(new TypeError('network error'));
      },
    });
    fetchMock.mockResolvedValue(new Response(body, { status: 200 }));

    // `open` comes first, then the stream fails.
    const error = await firstValueFrom(service.stream('p1', []).pipe(toArray())).catch(
      (e: unknown) => e,
    );

    expect((error as HttpErrorResponse).status).toBe(0);
  });

  it('emits nothing and fails nothing when aborted while reading', async () => {
    fetchMock.mockImplementation((_url: string, init: RequestInit) => {
      const body = new ReadableStream<Uint8Array>({
        start(controller) {
          init.signal?.addEventListener('abort', () =>
            controller.error(new DOMException('aborted', 'AbortError')),
          );
        },
      });
      return Promise.resolve(new Response(body, { status: 200 }));
    });
    const seen: string[] = [];
    const subscription = service.stream('p1', []).subscribe({
      next: (message) => seen.push(message.type),
      error: () => seen.push('error'),
      complete: () => seen.push('complete'),
    });
    await vi.waitFor(() => expect(seen).toEqual(['open']));

    subscription.unsubscribe();
    // Let the rejected read() settle; a leaked rejection would fail the test run.
    await new Promise((resolve) => setTimeout(resolve, 0));

    expect(seen).toEqual(['open']);
  });
});

/** A streamed response from raw bytes, to cut inside a character. */
function bytesResponse(chunks: Uint8Array[]): Response {
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      chunks.forEach((chunk) => controller.enqueue(chunk));
      controller.close();
    },
  });
  return new Response(body, { status: 200 });
}

function summary(message: LiveTailMessage): string {
  switch (message.type) {
    case 'open':
      return 'open';
    case 'log':
      return `log ${message.entry.message}`;
    case 'dropped':
      return `dropped ${message.count}`;
  }
}
