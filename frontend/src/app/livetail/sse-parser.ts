export interface SseEvent {
  /** `message` when the server sent no `event:` field. */
  event: string;
  data: string;
  id: string | null;
}

/**
 * Incremental `text/event-stream` parser for the fields the live tail uses (`event`, `data`, `id`).
 * Chunks from the network can end anywhere, even in the middle of a line, so unfinished lines wait
 * for the next chunk. Comments (`:keepalive`) are skipped.
 */
export class SseParser {
  private buffer = '';
  private event = '';
  private data: string[] = [];
  private id: string | null = null;

  push(chunk: string): SseEvent[] {
    this.buffer += chunk;
    const events: SseEvent[] = [];
    let end: number;
    while ((end = this.buffer.search(/[\r\n]/)) >= 0) {
      // A trailing \r may be the first half of \r\n: wait until the next chunk tells.
      if (this.buffer[end] === '\r' && end === this.buffer.length - 1) {
        break;
      }
      const line = this.buffer.slice(0, end);
      const separator = this.buffer.startsWith('\r\n', end) ? 2 : 1;
      this.buffer = this.buffer.slice(end + separator);
      const event = this.line(line);
      if (event) {
        events.push(event);
      }
    }
    return events;
  }

  private line(line: string): SseEvent | null {
    if (line === '') {
      const event =
        this.data.length > 0
          ? { event: this.event || 'message', data: this.data.join('\n'), id: this.id }
          : null;
      this.event = '';
      this.data = [];
      this.id = null;
      return event;
    }
    if (line.startsWith(':')) {
      return null;
    }
    const colon = line.indexOf(':');
    const field = colon < 0 ? line : line.slice(0, colon);
    let value = colon < 0 ? '' : line.slice(colon + 1);
    if (value.startsWith(' ')) {
      value = value.slice(1);
    }
    if (field === 'event') {
      this.event = value;
    } else if (field === 'data') {
      this.data.push(value);
    } else if (field === 'id') {
      this.id = value;
    }
    return null;
  }
}
