/**
 * Bagian "Izin kerja" di detail work order: wajib izin (sakelar), daftar izin WO, alasan WO belum boleh dimulai, dan
 * tombol buat izin. Membuka izin = pindah ke tab Izin kerja (?tab=permits&permit=…).
 */
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Plus, ShieldCheck } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDateTime } from '@/lib/format';
import { useSearchParams } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { Switch } from '@/components/ui/switch';
import { StatusBadge } from '@/components/shared';
import { PTW_BASE, PTW_KEY, STATUS_TONE, errorMessage, useWorkOrderPermits, workOrderPermitsKey, type WorkOrderPermits } from './common';

export default function WorkOrderPermitsSection({ woId, woStatus, canEdit }: { woId: string; woStatus: string; canEdit: boolean }) {
  const { t } = useTranslation('permit');
  const queryClient = useQueryClient();
  const [, setSearchParams] = useSearchParams();
  const { data } = useWorkOrderPermits(woId);
  const locked = woStatus === 'CLOSED' || woStatus === 'CANCELLED';
  const toggle = useMutation({
    mutationFn: async (required: boolean) => (await api.put<WorkOrderPermits>(`${PTW_BASE}/work-orders/${woId}/requirement`, { required })).data,
    onSuccess: (d) => {
      queryClient.setQueryData(workOrderPermitsKey(woId), d);
      queryClient.invalidateQueries({ queryKey: [PTW_KEY] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  // Pindah ke tab Izin kerja tanpa membawa filter daftar WO (status WO tidak berlaku untuk izin).
  const go = (params: Record<string, string>) => setSearchParams(() => {
    const next = new URLSearchParams({ tab: 'permits' });
    Object.entries(params).forEach(([k, v]) => next.set(k, v));
    return next;
  });
  if (!data) return null;

  return (
    <section aria-labelledby="wo-permits" className="space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 id="wo-permits" className="flex items-center gap-2 text-sm font-semibold text-foreground">
          <ShieldCheck className="size-4" aria-hidden />{t('wo.title')}
        </h3>
        {canEdit && !locked && (
          <Button size="sm" variant="ghost" onClick={() => go({ newPermit: woId })}><Plus aria-hidden />{t('wo.create')}</Button>
        )}
      </div>
      <label className="flex items-center justify-between gap-3 rounded-md border border-border px-3 py-2 text-sm">
        <span>
          <span className="block font-medium">{t('wo.required')}</span>
          <span className="block text-xs text-muted-foreground">{t('wo.requiredHint')}</span>
        </span>
        <Switch checked={data.required} disabled={!canEdit || locked || toggle.isPending} onCheckedChange={(v: boolean) => toggle.mutate(v)}
          aria-label={t('wo.required')} />
      </label>
      {data.startBlocker && (woStatus === 'OPEN' || woStatus === 'ASSIGNED') && (
        <p className="flex items-start gap-2 rounded-md bg-warning-subtle px-3 py-2 text-xs text-warning-text">
          <AlertTriangle className="mt-0.5 size-3.5 shrink-0" aria-hidden />{data.startBlocker}
        </p>
      )}
      {data.permits.length > 0 && (
        <ul className="divide-y divide-border rounded-md border border-border">
          {data.permits.map((p) => (
            <li key={p.id}>
              <button type="button" onClick={() => go({ permit: p.id })}
                className="flex w-full flex-wrap items-center justify-between gap-2 px-3 py-2 text-left text-sm hover:bg-muted/50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring">
                <span className="min-w-0">
                  <span className="block font-mono text-xs">{p.permitNumber}</span>
                  <span className="block">{p.title}</span>
                  <span className="block text-xs text-muted-foreground">{formatDateTime(p.validFrom)} – {formatDateTime(p.validTo)}</span>
                </span>
                <span className="flex flex-col items-end gap-1">
                  <StatusBadge status={p.status} label={t(`status.${p.status}`)} tone={STATUS_TONE[p.status]} />
                  {p.expired && <StatusBadge status="Expired" label={t('status.Expired')} tone="danger" />}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
