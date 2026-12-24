import { DatePipe, KeyValuePipe } from '@angular/common';
import { Component, input, output } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatTooltipModule } from '@angular/material/tooltip';
import { LogEntry } from './log.service';

export type DetailFilter = { field: 'service'; value: string } | { field: 'prop'; value: string };

/**
 * Everything about one entry. All log content is untrusted and is shown with text interpolation only
 * (never innerHTML), so markup in a message is displayed, not executed.
 */
@Component({
  selector: 'app-log-detail',
  imports: [DatePipe, KeyValuePipe, MatButtonModule, MatIconModule, MatTooltipModule],
  templateUrl: './log-detail.html',
  styleUrl: './log-detail.scss',
})
export class LogDetail {
  readonly entry = input.required<LogEntry>();
  readonly closed = output<void>();
  readonly filterBy = output<DetailFilter>();

  protected hasProperties(entry: LogEntry): boolean {
    return Object.keys(entry.properties ?? {}).length > 0;
  }
}
