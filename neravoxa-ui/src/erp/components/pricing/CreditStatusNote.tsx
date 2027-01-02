/**
 * Ringkasan kredit pelanggan untuk form & detail Sales Order: batas, pemakaian (piutang + pesanan terbuka), sisa, dan
 * perkiraan setelah pesanan ini. Tidak tampil bila pelanggan tanpa batas dan tidak ditahan.
 */
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Ban, ShieldCheck } from 'lucide-react';
import { formatRupiah } from '@/lib/format';
import { cn } from '@/lib/utils';
import { num, useCreditStatus } from './common';

export default function CreditStatusNote({ partyId, orderValue = 0, className }: {
  partyId: string | null | undefined;
  /** Nilai pesanan yang belum terhitung di pemakaian (SO Draft); 0 untuk SO yang sudah di-submit. */
  orderValue?: number;
  className?: string;
}) {
  const { t } = useTranslation('pricing');
  const { data } = useCreditStatus(partyId);
  if (!data) return null;
  if (data.isOnHold) {
    return (
      <p role="status" className={cn('flex items-start gap-2 rounded-md bg-danger-subtle px-3 py-2 text-sm text-danger-text', className)}>
        <Ban className="mt-0.5 size-4 shrink-0" aria-hidden />
        <span>{t('note.onHold', { reason: data.holdReason || '—' })}</span>
      </p>
    );
  }
  if (data.creditLimit == null) return null;
  const limit = num(data.creditLimit);
  const exposure = num(data.exposure);
  const projected = exposure + Math.max(0, orderValue);
  const over = projected > limit + 0.005;
  const enforced = data.mode !== 'Off';
  const Icon = over ? AlertTriangle : ShieldCheck;
  return (
    <div role="status" className={cn('flex items-start gap-2 rounded-md px-3 py-2 text-sm',
      over && enforced ? 'bg-warning-subtle text-warning-text' : 'bg-muted/50 text-muted-foreground', className)}>
      <Icon className="mt-0.5 size-4 shrink-0" aria-hidden />
      <div className="min-w-0 space-y-0.5">
        <p>
          {t('note.summary', { limit: formatRupiah(limit), exposure: formatRupiah(exposure), available: formatRupiah(limit - exposure) })}
        </p>
        {orderValue > 0 && (
          <p className={cn(over && 'font-medium')}>
            {over
              ? t(data.mode === 'Block' ? 'note.overBlock' : 'note.over', { projected: formatRupiah(projected), excess: formatRupiah(projected - limit) })
              : t('note.within', { projected: formatRupiah(projected) })}
          </p>
        )}
        {!enforced && <p className="text-xs">{t('note.notEnforced')}</p>}
      </div>
    </div>
  );
}
