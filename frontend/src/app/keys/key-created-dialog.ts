import { ClipboardModule } from '@angular/cdk/clipboard';
import { Component, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatTooltipModule } from '@angular/material/tooltip';
import { CreatedApiKey } from './api-key.service';

/**
 * The one place the full key is ever shown. Closing needs an explicit click (no backdrop or Escape),
 * so the key isn't lost by accident before it was copied. Result: `true` for "I have copied the key",
 * `false` for the X (the caller then undoes the creation).
 */
@Component({
  selector: 'app-key-created-dialog',
  imports: [ClipboardModule, MatButtonModule, MatDialogModule, MatIconModule, MatTooltipModule],
  template: `
    <div class="title-row">
      <h2 mat-dialog-title>API key "{{ data.name }}" created</h2>
      <button
        mat-icon-button
        class="close"
        aria-label="Close and discard this key"
        matTooltip="Discard this key"
        [mat-dialog-close]="false"
      >
        <mat-icon>close</mat-icon>
      </button>
    </div>
    <mat-dialog-content>
      <p class="warning">
        <mat-icon>warning</mat-icon>
        Copy the key now. It is stored hashed and can't be shown again.
      </p>
      <div class="key-row">
        <code class="key">{{ data.key }}</code>
        <button
          mat-stroked-button
          [cdkCopyToClipboard]="data.key"
          (cdkCopyToClipboardCopied)="copied.set($event)"
        >
          <mat-icon>{{ copied() ? 'check' : 'content_copy' }}</mat-icon>
          {{ copied() ? 'Copied' : 'Copy' }}
        </button>
      </div>

      <h3>Send a test log</h3>
      <div class="snippet-wrap">
        <pre class="snippet">{{ curlExample }}</pre>
        <button
          mat-icon-button
          class="snippet-copy"
          aria-label="Copy curl command"
          matTooltip="{{ curlCopied() ? 'Copied' : 'Copy command' }}"
          [cdkCopyToClipboard]="curlExample"
          (cdkCopyToClipboardCopied)="curlCopied.set($event)"
        >
          <mat-icon>{{ curlCopied() ? 'check' : 'content_copy' }}</mat-icon>
        </button>
      </div>

      <h3>Or use the Logback appender</h3>
      <p>
        Configure the appender with this key and the backend's base URL; the demo app reads them
        from <code>TRACEWELL_API_KEY</code> and <code>TRACEWELL_URL</code> (see the README).
      </p>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-flat-button [mat-dialog-close]="true">I have copied the key</button>
    </mat-dialog-actions>
  `,
  styles: `
    .warning {
      display: flex;
      gap: 8px;
      align-items: center;
      color: var(--mat-sys-error);
    }
    .key-row {
      display: flex;
      gap: 12px;
      align-items: center;
    }
    .key {
      flex: 1;
      padding: 8px 12px;
      border-radius: 4px;
      background: var(--mat-sys-surface-container-high);
      word-break: break-all;
    }
    .title-row {
      display: flex;
      align-items: center;
      justify-content: space-between;
      padding-right: 8px;
    }
    .snippet-wrap {
      position: relative;
    }
    .snippet-copy {
      position: absolute;
      top: 4px;
      right: 4px;
    }
    .snippet {
      margin: 0;
      padding: 12px 48px 12px 12px;
      border-radius: 4px;
      background: var(--mat-sys-surface-container-high);
      white-space: pre-wrap;
      word-break: break-all;
      font-size: 12px;
    }
  `,
})
export class KeyCreatedDialog {
  protected readonly data = inject<CreatedApiKey>(MAT_DIALOG_DATA);
  protected readonly copied = signal(false);
  protected readonly curlCopied = signal(false);
  protected readonly origin = window.location.origin;
  protected readonly curlExample =
    `curl -X POST ${this.origin}/api/ingest \\\n` +
    `  -H "X-API-Key: ${this.data.key}" \\\n` +
    `  -H "Content-Type: application/json" \\\n` +
    `  -d '{"entries":[{"level":"INFO","service":"my-app","message":"Hello from curl"}]}'`;
}
