import { SseParser } from './sse-parser';

describe('SseParser', () => {
  it('parses named events with id and data', () => {
    const events = new SseParser().push('event:log\nid:42\ndata:{"id":42}\n\n');

    expect(events).toEqual([{ event: 'log', id: '42', data: '{"id":42}' }]);
  });

  it('waits for the rest of an event split across chunks, even mid-line', () => {
    const parser = new SseParser();

    expect(parser.push('event:lo')).toEqual([]);
    expect(parser.push('g\ndata:{"a":')).toEqual([]);
    expect(parser.push('1}\n')).toEqual([]);
    expect(parser.push('\n')).toEqual([{ event: 'log', id: null, data: '{"a":1}' }]);
  });

  it('returns every event of a chunk in order', () => {
    const events = new SseParser().push(
      'data:one\n\ndata:two\n\nevent:dropped\ndata:{"count":3}\n\n',
    );

    expect(events.map((e) => [e.event, e.data])).toEqual([
      ['message', 'one'],
      ['message', 'two'],
      ['dropped', '{"count":3}'],
    ]);
  });

  it('skips comments such as keepalives', () => {
    const events = new SseParser().push(':connected\n\n:keepalive\n\ndata:x\n\n');

    expect(events).toEqual([{ event: 'message', id: null, data: 'x' }]);
  });

  it('handles CRLF and CR line endings, including a CRLF split between chunks', () => {
    const parser = new SseParser();

    expect(parser.push('data:a\r')).toEqual([]);
    expect(parser.push('\n\r\ndata:b\r\r')).toEqual([{ event: 'message', id: null, data: 'a' }]);
    // The last \r could still become \r\n; either way it ends the event.
    expect(parser.push('\n')).toEqual([{ event: 'message', id: null, data: 'b' }]);
  });

  it('joins multi-line data and strips one leading space', () => {
    const events = new SseParser().push('data: first\ndata:  second\n\n');

    expect(events[0].data).toBe('first\n second');
  });

  it('does not carry the event name over to the next event', () => {
    const events = new SseParser().push('event:log\ndata:a\n\ndata:b\n\n');

    expect(events.map((e) => e.event)).toEqual(['log', 'message']);
  });

  it('treats a field line without a colon as a field with an empty value', () => {
    // `data` alone is an empty data line, which still makes an event.
    expect(new SseParser().push('data\n\n')).toEqual([{ event: 'message', id: null, data: '' }]);
    expect(new SseParser().push('data:\n\n')).toEqual([{ event: 'message', id: null, data: '' }]);
  });

  it('ignores unknown fields and retry', () => {
    const events = new SseParser().push('retry:5000\nfoo:bar\nevent:log\ndata:x\n\n');

    expect(events).toEqual([{ event: 'log', id: null, data: 'x' }]);
  });

  it('does not dispatch an event that has no data line', () => {
    expect(new SseParser().push('event:log\nid:5\n\n')).toEqual([]);
  });

  it('reports the id of an event without a name as a plain message', () => {
    expect(new SseParser().push('id:9\ndata:x\n\n')).toEqual([
      { event: 'message', id: '9', data: 'x' },
    ]);
  });

  it('keeps colons inside values', () => {
    const events = new SseParser().push('data:{"a":"b:c"}\n\n');

    expect(events[0].data).toBe('{"a":"b:c"}');
  });
});
