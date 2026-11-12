import { Component, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { form, FormField, validate } from '@angular/forms/signals';
import { Banking, AuditEvent, uuid } from '../../core/banking';
import { apiError } from '../../core/session';
import { Inquiry } from '../../shared/inquiry/inquiry';
@Component({
  selector: 'app-audit',
  imports: [DatePipe, FormField, Inquiry],
  templateUrl: './audit.html',
  styleUrl: './audit.css',
})
export class Audit {
  private readonly api = inject(Banking);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly rows = signal<AuditEvent[]>([]);
  readonly loaded = signal(false);
  readonly model = signal({ correlation: '', limit: '100' });
  readonly fields = form(this.model, (p) => {
    validate(p.correlation, ({ value }) =>
      !value().trim() || uuid(value())
        ? undefined
        : { kind: 'uuid', message: 'Correlação deve ser UUID.' },
    );
    validate(p.limit, ({ value }) =>
      /^[0-9]+$/.test(value()) && +value() >= 1 && +value() <= 100
        ? undefined
        : { kind: 'limit', message: 'Informe de 1 a 100.' },
    );
  });
  async search() {
    if (this.busy() || this.fields().invalid()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      const m = this.model();
      this.rows.set(
        await this.api.get<AuditEvent[]>('/admin/audit-events', {
          limit: Number(m.limit),
          ...(m.correlation.trim() ? { correlation: m.correlation.trim() } : {}),
        }),
      );
      this.loaded.set(true);
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
}
