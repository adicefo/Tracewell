import { HttpErrorResponse } from '@angular/common/http';
import { describeWithFields, toApiError } from './api-error';

describe('toApiError', () => {
  it('reads detail and field errors from problem details', () => {
    const error = new HttpErrorResponse({
      status: 400,
      error: {
        title: 'Bad Request',
        detail: 'Request validation failed',
        errors: { email: 'must be a well-formed email address', ignored: 42 },
      },
    });

    expect(toApiError(error)).toEqual({
      status: 400,
      message: 'Request validation failed',
      fieldErrors: { email: 'must be a well-formed email address' },
    });
  });

  it('falls back to the title when there is no detail', () => {
    const error = new HttpErrorResponse({ status: 404, error: { title: 'Not Found' } });

    expect(toApiError(error).message).toBe('Not Found');
  });

  it('never shows a non-problem body, such as a proxy error page', () => {
    const error = new HttpErrorResponse({ status: 502, error: '<html>Bad gateway</html>' });

    expect(toApiError(error).message).toBe('The server had a problem. Please try again later.');
  });

  it('explains network failures', () => {
    const error = new HttpErrorResponse({ status: 0, error: new ProgressEvent('error') });

    expect(toApiError(error).message).toContain('Cannot reach the server');
  });

  it('handles errors that are not HTTP errors', () => {
    expect(toApiError(new Error('boom')).status).toBe(-1);
  });
});

describe('describeWithFields', () => {
  it('appends field messages', () => {
    expect(
      describeWithFields({
        status: 400,
        message: 'Request validation failed',
        fieldErrors: { q: 'too long', cursor: 'invalid' },
      }),
    ).toBe('Request validation failed (q: too long; cursor: invalid)');
  });

  it('returns the message alone when there are no field errors', () => {
    expect(describeWithFields({ status: 500, message: 'Oops', fieldErrors: {} })).toBe('Oops');
  });
});
