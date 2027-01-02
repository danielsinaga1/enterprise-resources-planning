/** Cek: pindai kode apa saja → apa ini, berapa stoknya, dan di mana. Pick list / lembar hitung langsung membuka kerjanya. */
import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Link } from '@/lib/router';
import { FormError } from '../sales/dialog-parts-b';
import ScanBar from './ScanBar';
import { BC_BASE, errorMessage, num, qty, type ScanMatch, type StockInfo } from './common';

export default function CheckTab({ onOpenPick, onOpenCount }: { onOpenPick: (id: string) => void; onOpenCount: (id: string) => void }) {
  const { t } = useTranslation('barcode');
  const [found, setFound] = useState<ScanMatch | null>(null);
  const stock = useQuery({
    queryKey: ['barcodes', 'stock', found?.type, found?.id],
    queryFn: async () => (await api.get<StockInfo>(`${BC_BASE}/stock`, { params: { type: found!.type, id: found!.id } })).data,
    enabled: !!found,
  });
  const onMatch = (m: ScanMatch) => {
    if (m.type === 'pick') onOpenPick(m.id);
    else if (m.type === 'count') onOpenCount(m.id);
    else setFound(m);
    return { ok: true, message: `${t(`types.${m.type}`)} ${m.code}` };
  };
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <ScanBar label={t('check.scan')} hint={t('check.hint')} onMatch={onMatch} />
      {found && (
        <section aria-label={t('check.result')} className="overflow-hidden rounded-lg border border-border bg-card">
          <div className="space-y-1 p-4">
            <p className="text-xs text-muted-foreground">{t(`types.${found.type}`)}</p>
            <h2 className="break-words text-lg font-semibold">{found.type === 'bin' ? found.code : found.itemName}</h2>
            <p className="break-all font-mono text-sm text-muted-foreground">{found.type === 'bin' ? found.warehouseName : found.itemCode}</p>
            {found.lotNumber && <p className="text-sm">{t('fields.lot')} {found.lotNumber}{found.expiryDate ? ` · ${t('fields.expires', { date: formatDate(found.expiryDate) })}` : ''}</p>}
            {found.type === 'item' && num(found.packQty) !== 1 && (
              <p className="text-sm">{t('check.pack', { label: found.packLabel ?? found.code, qty: qty(found.packQty), unit: found.unit })}</p>
            )}
            {found.type === 'serial' && (
              <p className="text-sm">{found.serialNo} · <Link className="text-primary underline-offset-4 hover:underline" to={`/serial-numbers?tab=serials&serial=${found.serialId}`}>{t('check.serialHistory')}</Link></p>
            )}
          </div>
          {stock.isLoading && <p className="border-t border-border p-4 text-sm text-muted-foreground">{t('common.loading')}</p>}
          {stock.error && <div className="border-t border-border p-4"><FormError message={errorMessage(stock.error, t('common.failed'))} /></div>}
          {stock.data && found.type !== 'bin' && (
            <StockList title={t('check.perWarehouse')} empty={t('check.noStock')}
              rows={stock.data.warehouses.map((w) => ({ key: w.warehouseId, main: w.warehouseName, sub: '', amount: `${qty(w.quantity)} ${w.unit}` }))} />
          )}
          {stock.data && (found.type === 'bin' || stock.data.locations.length > 0) && (
            <StockList title={t(found.type === 'bin' ? 'check.contents' : 'check.perBin')} empty={t('check.emptyBin')}
              rows={stock.data.locations.map((l) => ({
                key: `${l.itemId}|${l.warehouseId}|${l.binId}|${l.lotId}`,
                main: found.type === 'bin' ? l.itemName : l.binCode ?? t('fields.noBin'),
                sub: [found.type === 'bin' ? l.itemCode : l.warehouseName, l.lotNumber, l.expiryDate ? t('fields.expires', { date: formatDate(l.expiryDate) }) : null].filter(Boolean).join(' · '),
                amount: `${qty(l.quantity)} ${l.unit}`,
              }))} />
          )}
        </section>
      )}
    </div>
  );
}

function StockList({ title, rows, empty }: { title: string; empty: string; rows: Array<{ key: string; main: string; sub: string; amount: string }> }) {
  return (
    <div className="border-t border-border">
      <h3 className="bg-muted/50 px-4 py-2 text-xs font-medium text-muted-foreground">{title}</h3>
      <ul className="divide-y divide-border text-sm">
        {rows.map((r) => (
          <li key={r.key} className="flex items-start justify-between gap-3 px-4 py-2.5">
            <span className="min-w-0"><span className="block break-words">{r.main}</span>{r.sub && <span className="block text-xs text-muted-foreground">{r.sub}</span>}</span>
            <span className="num shrink-0 font-medium">{r.amount}</span>
          </li>
        ))}
        {rows.length === 0 && <li className="px-4 py-4 text-muted-foreground">{empty}</li>}
      </ul>
    </div>
  );
}
