import { HttpErrorResponse } from '@angular/common/http';

/** What the UI needs from a failed request: one message, plus per-field messages for forms. */
export interface ApiError {
  status: number;
  message: string;
  fieldErrors: Record<string, string>;
}

/**
 * Reads the backend's RFC 7807 problem details (`detail`, `title`, `errors`). Anything else, such as
 * a proxy error page or a network failure, gets a generic message so raw responses never reach the UI.
 */
export function toApiError(error: unknown): ApiError {
  if (!(error instanceof HttpErrorResponse)) {
    return { status: -1, message: 'Something went wrong. Please try again.', fieldErrors: {} };
  }
  if (error.status === 0) {
    return {
      status: 0,
      message: 'Cannot reach the server. Check your connection and that the backend is running.',
      fieldErrors: {},
    };
  }
  const body: unknown = error.error;
  const problem = isRecord(body) ? body : {};
  const fieldErrors: Record<string, string> = {};
  const errors = problem['errors'];
  if (isRecord(errors)) {
    for (const [field, message] of Object.entries(errors)) {
      if (typeof message === 'string') {
        fieldErrors[field] = message;
      }
    }
  }
  const detail = problem['detail'];
  const title = problem['title'];
  const message =
    typeof detail === 'string' && detail
      ? detail
      : typeof title === 'string' && title
        ? title
        : fallbackMessage(error.status);
  return { status: error.status, message, fieldErrors };
}

/** "Request validation failed (q: must be at most 500 characters)" for errors without a form field. */
export function describeWithFields(error: ApiError): string {
  const fields = Object.entries(error.fieldErrors).map(
    ([field, message]) => `${field}: ${message}`,
  );
  return fields.length ? `${error.message} (${fields.join('; ')})` : error.message;
}

function fallbackMessage(status: number): string {
  if (status >= 500) {
    return 'The server had a problem. Please try again later.';
  }
  return `Request failed (HTTP ${status}).`;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}
