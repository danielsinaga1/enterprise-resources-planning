/**
 * Kurs penjabaran per periode: bawaan dari Valas & Kurs (penutup = kurs terakhir ≤ akhir periode; rata-rata = rata-rata kurs harian
 * sejak awal tahun buku, atau kurs penutup bila tidak ada), bisa ditimpa khusus periode ini.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field, LoadingState } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { KON_BASE, errorMessage, rateText, type RateRow, type RatesResponse } from './common';

type Draft = { closing: string; average: string };

export default function RatesDialog({ period, canEdit, onClose }: { period: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const key = ['consolidation', 'rates', period];
  const { data, isLoading } = useQuery({
    queryKey: key,
    queryFn: async () => (await api.get<RatesResponse>(`${KON_BASE}/rates`, { params: { period } })).data,
  });
  const [draft, setDraft] = useState<Record<string, Draft>>({});
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async (v: { currency: string; closing: number | null; average: number | null }) =>
      (await api.put<RatesResponse>(`${KON_BASE}/rates`, { period, currencyCode: v.currency, closingRate: v.closing, averageRate: v.average })).data,
    onSuccess: (res, v) => {
      queryClient.setQueryData(key, res);
      queryClient.invalidateQueries({ queryKey: ['consolidation', 'worksheet', period] });
      setDraft((prev) => {
        const next = { ...prev };
        delete next[v.currency];
        return next;
      });
      setError('');
      toast.success(t('rates.saved', { currency: v.currency }));
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const locked = data?.status === 'Final';
  const editable = canEdit && !locked;
  const current = (r: RateRow): Draft => draft[r.currencyCode]
    ?? { closing: r.closingRate != null ? String(r.closingRate) : '', average: r.averageRate != null ? String(r.averageRate) : '' };
  const parse = (s: string) => (s.trim() === '' ? null : Number(s));
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('rates.title', { period })}</DialogTitle>
          <DialogDescription>{t('rates.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {isLoading && <LoadingState size="sm" />}
          {locked && <p role="status" className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('rates.locked')}</p>}
          {data && data.currencies.length === 0 && <p className="text-sm text-muted-foreground">{t('rates.none')}</p>}
          {data?.currencies.map((r) => {
            const dr = current(r);
            const set = (patch: Partial<Draft>) => setDraft({ ...draft, [r.currencyCode]: { ...dr, ...patch } });
            const averageHint = r.defaultAverage != null
              ? t('rates.defaultAverage', { rate: rateText(r.defaultAverage), count: r.averageCount })
              : r.defaultClosing != null ? t('rates.averageFromClosing') : t('rates.missing');
            return (
              <section key={r.currencyCode} aria-labelledby={`kon-rate-${r.currencyCode}`} className="space-y-2 rounded-md border border-border p-3">
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <h3 id={`kon-rate-${r.currencyCode}`} className="text-sm font-semibold">{r.currencyCode}</h3>
                  {r.entities.length > 0 && <span className="text-xs text-muted-foreground">{t('rates.entities', { codes: r.entities.join(', ') })}</span>}
                </div>
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                  <Field label={t('rates.closing', { currency: r.currencyCode })}
                    hint={r.defaultClosing != null ? t('rates.defaultClosing', { rate: rateText(r.defaultClosing), date: formatDate(r.defaultClosingDate) }) : t('rates.missing')}>
                    <NumberInput min={0} step="any" value={dr.closing} disabled={!editable} placeholder={r.defaultClosing != null ? String(r.defaultClosing) : ''}
                      onChange={(e) => set({ closing: e.target.value })} />
                  </Field>
                  <Field label={t('rates.average', { currency: r.currencyCode })} hint={averageHint}>
                    <NumberInput min={0} step="any" value={dr.average} disabled={!editable} placeholder={r.defaultAverage != null ? String(r.defaultAverage) : ''}
                      onChange={(e) => set({ average: e.target.value })} />
                  </Field>
                </div>
                <p className="text-sm">{t('rates.effective', { closing: rateText(r.effectiveClosing), average: rateText(r.effectiveAverage) })}</p>
                {editable && (
                  <div className="flex flex-wrap justify-end gap-2">
                    {(r.closingRate != null || r.averageRate != null) && (
                      <Button variant="outline" size="sm" disabled={save.isPending}
                        onClick={() => save.mutate({ currency: r.currencyCode, closing: null, average: null })}>{t('rates.useDefault')}</Button>
                    )}
                    <Button size="sm" disabled={save.isPending || !draft[r.currencyCode]}
                      onClick={() => save.mutate({ currency: r.currencyCode, closing: parse(dr.closing), average: parse(dr.average) })}>{t('common.save')}</Button>
                  </div>
                )}
              </section>
            );
          })}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.close')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
