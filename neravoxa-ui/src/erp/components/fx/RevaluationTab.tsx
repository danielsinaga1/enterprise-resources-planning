/** Revaluasi akhir bulan: pratinjau sisa dokumen valas × kurs penutup, posting (dengan jurnal balik), riwayat. */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatRupiah } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { ConfirmDialog, Field } from '@/components/shared';
import { ScrollRegion } from '../sales/dialog-parts-b';
import { FX_BASE, errorMessage, fc, num, previousMonth, rateText, type RevalPreview, type RevalRow } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

function Signed({ value }: { value: unknown }) {
  const n = num(value as string);
  return <span className={cn('num', n < 0 ? 'text-danger-text' : n > 0 && 'text-success-text')}>{formatRupiah(n)}</span>;
}

export default function RevaluationTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('fx');
  const queryClient = useQueryClient();
  const [period, setPeriod] = useState(previousMonth());
  const [confirming, setConfirming] = useState(false);
  const valid = /^\d{4}-\d{2}$/.test(period);
  const preview = useQuery({
    queryKey: ['fx', 'revaluation-preview', period],
    queryFn: async () => (await api.get<RevalPreview>(`${FX_BASE}/revaluations/preview`, { params: { period } })).data,
    enabled: valid,
  });
  const history = useQuery({
    queryKey: ['fx', 'revaluations'],
    queryFn: async () => (await api.get<RevalRow[]>(`${FX_BASE}/revaluations`)).data,
  });
  const post = useMutation({
    mutationFn: async () => (await api.post<RevalRow>(`${FX_BASE}/revaluations`, { period })).data,
    onSuccess: (r) => { toast.success(t('reval.posted', { journal: r.journalNumber, reversal: r.reversalNumber })); setConfirming(false);
      queryClient.invalidateQueries({ queryKey: ['fx'] }); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const pv = preview.data;
  const blocked = !pv || pv.alreadyPosted || pv.missingRates.length > 0 || pv.lines.length === 0;
  return (
    <div className="space-y-6">
      <section aria-labelledby="fx-reval" className="space-y-3">
        <h2 id="fx-reval" className="text-base font-semibold">{t('reval.title')}</h2>
        <p className="text-sm text-muted-foreground">{t('reval.hint')}</p>
        <div className="flex flex-wrap items-end gap-3">
          <Field label={t('reval.period')} className="w-44">
            <Input type="month" value={period} onChange={(e) => setPeriod(e.target.value)} />
          </Field>
          {canEdit && <Button onClick={() => setConfirming(true)} disabled={blocked || post.isPending}>{t('reval.post')}</Button>}
        </div>
        {pv && (
          <div className="space-y-2">
            {pv.alreadyPosted && <p role="status" className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('reval.alreadyPosted', { period: pv.period })}</p>}
            {pv.missingRates.length > 0 && (
              <p role="alert" className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text">
                {t('reval.missingRates', { currencies: pv.missingRates.join(', '), date: formatDate(pv.rateDate) })}
              </p>
            )}
            {Object.keys(pv.closingRates).length > 0 && (
              <p className="text-sm text-muted-foreground">
                {t('reval.closingRates', { date: formatDate(pv.rateDate) })}{' '}
                {Object.entries(pv.closingRates).filter(([, r]) => r != null).map(([c, r]) => `${c} ${rateText(r)}`).join(' · ')}
              </p>
            )}
            <ScrollRegion label={t('reval.tableLabel')} className="rounded-md border border-border">
              <table className="w-full min-w-[760px] text-sm">
                <thead className="bg-muted/50">
                  <tr>
                    <th className={`${th} text-left`}>{t('docs.cols.document')}</th>
                    <th className={`${th} text-left`}>{t('docs.cols.party')}</th>
                    <th className={`${th} text-right`}>{t('docs.cols.outstanding')}</th>
                    <th className={`${th} text-right`}>{t('reval.cols.book')}</th>
                    <th className={`${th} text-right`}>{t('reval.cols.revalued')}</th>
                    <th className={`${th} text-right`}>{t('reval.cols.diff')}</th>
                  </tr>
                </thead>
                <tbody>
                  {pv.lines.map((l) => (
                    <tr key={l.fxDocumentId} className="border-t border-border">
                      <td className="px-2 py-1.5 font-mono">{l.docNumber}<span className="block font-sans text-xs text-muted-foreground">{t(`docTypes.${l.docType}`)}</span></td>
                      <td className="px-2 py-1.5">{l.partyName}</td>
                      <td className="num px-2 py-1.5 text-right">{fc(l.currencyCode, l.foreignOutstanding)}</td>
                      <td className="num px-2 py-1.5 text-right">{formatRupiah(l.bookIdr)}</td>
                      <td className="num px-2 py-1.5 text-right">{formatRupiah(l.revaluedIdr)}<span className="block text-xs text-muted-foreground">@ {rateText(l.closingRate)}</span></td>
                      <td className="px-2 py-1.5 text-right"><Signed value={l.gain} /></td>
                    </tr>
                  ))}
                  {pv.lines.length === 0 && <tr><td colSpan={6} className="px-2 py-6 text-center text-muted-foreground">{t('reval.empty')}</td></tr>}
                </tbody>
                {pv.lines.length > 0 && (
                  <tfoot className="border-t border-border bg-muted/30 font-medium">
                    <tr>
                      <td colSpan={5} className="px-2 py-1.5 text-right">{t('reval.totals', { gain: formatRupiah(pv.totalGain), loss: formatRupiah(pv.totalLoss) })}</td>
                      <td className="px-2 py-1.5 text-right"><Signed value={pv.net} /></td>
                    </tr>
                  </tfoot>
                )}
              </table>
            </ScrollRegion>
          </div>
        )}
        {preview.error && <p role="alert" className="text-sm text-danger-text">{errorMessage(preview.error, t('common.failed'))}</p>}
      </section>
      <section aria-labelledby="fx-reval-history" className="space-y-2">
        <h2 id="fx-reval-history" className="text-base font-semibold">{t('reval.history')}</h2>
        <ScrollRegion label={t('reval.history')} className="rounded-md border border-border">
          <table className="w-full min-w-[640px] text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th className={`${th} text-left`}>{t('reval.period')}</th>
                <th className={`${th} text-right`}>{t('reval.cols.gain')}</th>
                <th className={`${th} text-right`}>{t('reval.cols.loss')}</th>
                <th className={`${th} text-left`}>{t('reval.cols.journals')}</th>
                <th className={`${th} text-left`}>{t('reval.cols.by')}</th>
              </tr>
            </thead>
            <tbody>
              {(history.data ?? []).map((r) => (
                <tr key={r.id} className="border-t border-border">
                  <td className="px-2 py-1.5">{r.period}<span className="block text-xs text-muted-foreground">{t('reval.docCount', { count: r.lineCount })}</span></td>
                  <td className="num px-2 py-1.5 text-right text-success-text">{formatRupiah(r.totalGain)}</td>
                  <td className="num px-2 py-1.5 text-right text-danger-text">{formatRupiah(r.totalLoss)}</td>
                  <td className="px-2 py-1.5 font-mono text-xs">{r.journalNumber}{r.reversalNumber ? <span className="block text-muted-foreground">{t('reval.reversal')} {r.reversalNumber}</span> : null}</td>
                  <td className="px-2 py-1.5">{r.createdByName ?? '—'}</td>
                </tr>
              ))}
              {(history.data?.length ?? 0) === 0 && <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('reval.noHistory')}</td></tr>}
            </tbody>
          </table>
        </ScrollRegion>
      </section>
      <ConfirmDialog open={confirming} onOpenChange={setConfirming} title={t('reval.confirmTitle', { period })}
        description={pv ? t('reval.confirmDescription', { net: formatRupiah(pv.net), count: pv.lines.length }) : undefined}
        confirmLabel={t('reval.post')} loading={post.isPending} onConfirm={() => post.mutateAsync()} />
    </div>
  );
}
