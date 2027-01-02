/**
 * Pelacakan lot: saldo per lokasi dan riwayat lengkap (penerimaan dari pemasok, pindah rak, pemakaian & hasil produksi,
 * pengiriman ke pelanggan). Untuk produksi ditampilkan juga lot bahan/hasil pada data produksi yang sama.
 */
import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ArrowDownLeft, ArrowUpRight } from 'lucide-react';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import AllocationDialog from './AllocationDialog';
import { LB_BASE, daysLabel, errorMessage, expiryTone, qty, useLbSettings, type Lot, type Num } from './common';

interface TraceHistory {
  id: string;
  sourceType: 'Movement' | 'Opening' | 'BinTransfer';
  direction: 'In' | 'Out';
  quantity: Num;
  date: string;
  warehouseName: string;
  binCode: string | null;
  movementId: string | null;
  movementNumber: string | null;
  movementType: string | null;
  referenceType: string | null;
  referenceNumber: string | null;
  partyName: string | null;
  transferNumber: string | null;
  relatedLots?: Array<{ lotId: string; lotNumber: string; itemName: string }>;
}

interface Trace extends Lot {
  locations: Array<{ warehouseName: string; binCode: string | null; quantity: Num }>;
  history: TraceHistory[];
  inspections?: Array<{ id: string; inspectionNumber: string; stage: 'Receipt' | 'Production'; result: 'Passed' | 'Failed' | 'Conditional';
    inspectedAt: string; acceptedQty: Num; rejectedQty: Num; disposition: string | null }>;
}

export default function TraceDialog({ lotId, canEdit, onClose, onOpenLot }: {
  lotId: string;
  canEdit: boolean;
  onClose: () => void;
  onOpenLot: (id: string) => void;
}) {
  const { t } = useTranslation('lotbin');
  const { data: settings } = useLbSettings();
  const [movementId, setMovementId] = useState<string | null>(null);
  const { data, isLoading, error } = useQuery({
    queryKey: ['lotbin', 'trace', lotId],
    queryFn: async () => (await api.get<Trace>(`${LB_BASE}/lots/${lotId}/trace`)).data,
  });
  const warn = settings?.expiryWarningDays ?? 30;

  const source = (h: TraceHistory) => {
    if (h.sourceType === 'Opening') return t('trace.opening');
    if (h.sourceType === 'BinTransfer') return `${t('trace.binTransfer')} ${h.transferNumber ?? ''}`;
    const ref = h.referenceType ? t(`referenceTypes.${h.referenceType}`, { defaultValue: h.referenceType }) : t(`movementTypes.${h.movementType}`, { defaultValue: h.movementType ?? '' });
    return `${ref} ${h.referenceNumber ?? h.movementNumber ?? ''}`.trim();
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{data ? t('trace.title', { lot: data.lotNumber }) : t('common.loading')}</DialogTitle>
          <DialogDescription>{data ? `${data.itemName} · ${data.itemCode}` : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
          {error && <FormError message={errorMessage(error, t('common.failed'))} />}
          {data && (
            <>
              <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-4">
                <div><dt className="text-xs text-muted-foreground">{t('trace.mfgDate')}</dt><dd>{data.mfgDate ? formatDate(data.mfgDate) : '—'}</dd></div>
                <div>
                  <dt className="text-xs text-muted-foreground">{t('trace.expiryDate')}</dt>
                  <dd className="flex flex-wrap items-center gap-1.5">
                    {data.expiryDate ? formatDate(data.expiryDate) : '—'}
                    {data.daysLeft != null && <StatusBadge status="expiry" tone={expiryTone(data.daysLeft, warn)} label={daysLabel(t, data.daysLeft)} />}
                  </dd>
                </div>
                <div><dt className="text-xs text-muted-foreground">{t('trace.balance')}</dt><dd className="num font-medium">{qty(data.quantity)} {data.unit}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('trace.notes')}</dt><dd>{data.notes ?? '—'}</dd></div>
              </dl>

              <section>
                <h3 className="mb-1.5 text-sm font-medium">{t('trace.locations')}</h3>
                {data.locations.length === 0 ? <p className="text-sm text-muted-foreground">{t('trace.noLocations')}</p> : (
                  <ul className="flex flex-wrap gap-2 text-sm">
                    {data.locations.map((l) => (
                      <li key={`${l.warehouseName}-${l.binCode}`} className="rounded-md border border-border px-2 py-1">
                        {l.warehouseName}{l.binCode ? ` / ${l.binCode}` : ''}: <span className="num font-medium">{qty(l.quantity)} {data.unit}</span>
                      </li>
                    ))}
                  </ul>
                )}
              </section>

              {(data.inspections?.length ?? 0) > 0 && (
                <section>
                  <h3 className="mb-1.5 text-sm font-medium">{t('trace.quality')}</h3>
                  <ul className="space-y-1 text-sm">
                    {data.inspections!.map((q) => (
                      <li key={q.id} className="flex flex-wrap items-center gap-2">
                        <span className="font-medium">{q.inspectionNumber}</span>
                        <span className="text-xs text-muted-foreground">{formatDate(q.inspectedAt)}</span>
                        <StatusBadge status={q.result} label={t(`trace.qcResults.${q.result}`)}
                          tone={q.result === 'Passed' ? 'success' : q.result === 'Failed' ? 'danger' : 'warning'} />
                        {Number(q.rejectedQty) > 0 && <span className="text-xs text-danger-text">{t('trace.qcRejected', { qty: qty(q.rejectedQty) })}</span>}
                      </li>
                    ))}
                  </ul>
                </section>
              )}

              <section>
                <h3 className="mb-1.5 text-sm font-medium">{t('trace.history')}</h3>
                <div className="overflow-x-auto rounded-md border border-border">
                  <table className="w-full text-sm">
                    <thead className="bg-muted/50">
                      <tr>
                        <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('trace.cols.date')}</th>
                        <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('trace.cols.source')}</th>
                        <th className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('trace.cols.location')}</th>
                        <th className="px-2 py-1.5 text-right text-xs font-medium text-muted-foreground">{t('trace.cols.quantity')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {data.history.map((h) => (
                        <tr key={h.id} className="border-t border-border align-top">
                          <td className="num whitespace-nowrap px-2 py-1.5 text-muted-foreground">{formatDate(h.date)}</td>
                          <td className="px-2 py-1.5">
                            <span className="inline-flex items-center gap-1">
                              {h.direction === 'In'
                                ? <ArrowDownLeft className="size-3.5 text-success-text" aria-label={t('direction.In')} />
                                : <ArrowUpRight className="size-3.5 text-danger-text" aria-label={t('direction.Out')} />}
                              {source(h)}
                            </span>
                            {h.partyName && <span className="block text-xs text-muted-foreground">{h.partyName}</span>}
                            {h.relatedLots && h.relatedLots.length > 0 && (
                              <span className="block text-xs text-muted-foreground">
                                {t(h.direction === 'Out' ? 'trace.producedLots' : 'trace.consumedLots')}{' '}
                                {h.relatedLots.map((r, i) => (
                                  <span key={r.lotId}>
                                    {i > 0 && ', '}
                                    <button type="button" className="underline underline-offset-2 hover:text-foreground" onClick={() => onOpenLot(r.lotId)}>
                                      {r.lotNumber}
                                    </button>{' '}({r.itemName})
                                  </span>
                                ))}
                              </span>
                            )}
                          </td>
                          <td className="px-2 py-1.5">
                            {h.warehouseName}{h.binCode ? ` / ${h.binCode}` : ''}
                            {canEdit && h.movementId && (
                              <button type="button" className="block text-xs text-primary underline-offset-2 hover:underline"
                                onClick={() => setMovementId(h.movementId)}>
                                {t('trace.editAllocation')}
                              </button>
                            )}
                          </td>
                          <td className={`num px-2 py-1.5 text-right ${h.direction === 'In' ? 'text-success-text' : 'text-danger-text'}`}>
                            {h.direction === 'In' ? '+' : '−'}{qty(h.quantity)}
                          </td>
                        </tr>
                      ))}
                      {data.history.length === 0 && <tr><td colSpan={4} className="px-2 py-6 text-center text-muted-foreground">{t('trace.noHistory')}</td></tr>}
                    </tbody>
                  </table>
                </div>
              </section>
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
        {/* Di dalam DialogContent agar Radix menumpuk fokus & Escape dengan benar. */}
        {movementId && <AllocationDialog movementId={movementId} canEdit={canEdit} onClose={() => setMovementId(null)} />}
      </DialogContent>
    </Dialog>
  );
}
