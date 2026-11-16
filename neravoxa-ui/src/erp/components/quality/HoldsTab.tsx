/** Stok yang ditahan QC per item × gudang: menunggu pemeriksaan + ditolak tanpa tindak lanjut, dibanding stok gudang. */
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ShieldAlert } from 'lucide-react';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { FormError } from '../sales/dialog-parts-b';
import { QC_BASE, errorMessage, num, qty, type Num } from './common';

interface HoldRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseId: string;
  warehouseName: string;
  stock: Num;
  pendingQty: Num;
  rejectedQty: Num;
  heldQty: Num;
  freeQty: Num;
}

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const td = 'num px-2 py-1.5 text-right';

export default function HoldsTab({ onOpenPending, onOpenOpen, onOpenSettings }: {
  onOpenPending: () => void;
  onOpenOpen: () => void;
  onOpenSettings?: () => void;
}) {
  const { t } = useTranslation('quality');
  const { data, isLoading, error } = useQuery({
    queryKey: ['quality', 'holds'],
    queryFn: async () => (await api.get<{ data: HoldRow[]; holdEnabled: boolean }>(`${QC_BASE}/holds`)).data,
  });

  if (data && !data.holdEnabled) {
    return (
      <div className="flex flex-wrap items-center gap-2 rounded-md border border-border p-4 text-sm text-muted-foreground">
        <ShieldAlert className="size-4 shrink-0" aria-hidden />
        <span className="flex-1">{t('holds.disabled')}</span>
        {onOpenSettings && <Button size="sm" variant="outline" onClick={onOpenSettings}>{t('page.openSettings')}</Button>}
      </div>
    );
  }
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">{t('holds.hint')}</p>
      {error && <FormError message={errorMessage(error, t('common.failed'))} />}
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('holds.cols.item')}</th>
              <th className={`${th} text-right`}>{t('holds.cols.stock')}</th>
              <th className={`${th} text-right`}>{t('holds.cols.pending')}</th>
              <th className={`${th} text-right`}>{t('holds.cols.rejected')}</th>
              <th className={`${th} text-right`}>{t('holds.cols.free')}</th>
            </tr>
          </thead>
          <tbody>
            {(data?.data ?? []).map((r) => (
              <tr key={`${r.itemId}-${r.warehouseId}`} className="border-t border-border">
                <td className="px-2 py-1.5">{r.itemName}<span className="block text-xs text-muted-foreground">{r.itemCode} · {r.warehouseName}</span></td>
                <td className={td}>{qty(r.stock)} {r.unit}</td>
                <td className={td}>
                  {num(r.pendingQty) > 0
                    ? <button type="button" className="text-primary underline-offset-2 hover:underline" onClick={onOpenPending}>{qty(r.pendingQty)}</button> : '—'}
                </td>
                <td className={cn(td, num(r.rejectedQty) > 0 && 'text-danger-text')}>
                  {num(r.rejectedQty) > 0
                    ? <button type="button" className="underline-offset-2 hover:underline" onClick={onOpenOpen}>{qty(r.rejectedQty)}</button> : '—'}
                </td>
                <td className={cn(td, 'font-medium')}>{qty(r.freeQty)}</td>
              </tr>
            ))}
            {!isLoading && (data?.data.length ?? 0) === 0 && (
              <tr><td colSpan={5} className="px-2 py-8 text-center text-muted-foreground">{t('holds.empty')}</td></tr>
            )}
          </tbody>
        </table>
      </div>
    </div>
  );
}
