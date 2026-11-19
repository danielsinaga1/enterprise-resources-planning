/** Pemetaan kode akun entitas anak → akun detail grup: petakan otomatis (nomor/nama sama persis), ubah, simpan sekaligus. */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Wand2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ComboboxFilter, LoadingState } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { KON_BASE, errorMessage, useGroupAccounts, type MapsResponse } from './common';

export default function MappingDialog({ entityId, canEdit, onClose }: { entityId: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const key = ['consolidation', 'maps', entityId];
  const { data, isLoading } = useQuery({
    queryKey: key,
    queryFn: async () => (await api.get<MapsResponse>(`${KON_BASE}/entities/${entityId}/maps`)).data,
  });
  const accounts = useGroupAccounts();
  const options = useMemo(() => (accounts.data ?? []).map((a) => ({ value: a.id, label: `${a.accountNumber} ${a.name}`, hint: t(`section.${a.rootType}`) })),
    [accounts.data, t]);
  const [changes, setChanges] = useState<Record<string, string>>({});
  const [unmappedOnly, setUnmappedOnly] = useState(false);
  const [error, setError] = useState('');
  const after = (res: MapsResponse) => {
    queryClient.setQueryData(key, res);
    queryClient.invalidateQueries({ queryKey: ['consolidation'], predicate: (q) => q.queryKey[1] !== 'maps' });
    setError('');
  };
  const auto = useMutation({
    mutationFn: async () => (await api.post<MapsResponse>(`${KON_BASE}/entities/${entityId}/maps/auto`, {})).data,
    onSuccess: (res) => { after(res); toast.success(t('maps.autoDone', { count: res.autoMapped ?? 0 })); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const codes = data?.codes ?? [];
  const save = useMutation({
    mutationFn: async () => (await api.put<MapsResponse>(`${KON_BASE}/entities/${entityId}/maps`, {
      maps: Object.entries(changes).map(([sourceCode, accountId]) => ({
        sourceCode, sourceName: codes.find((c) => c.sourceCode === sourceCode)?.sourceName ?? null, accountId: accountId || null,
      })),
    })).data,
    onSuccess: (res) => { after(res); setChanges({}); toast.success(t('maps.saved')); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valueOf = (code: string, original: string | null) => changes[code] ?? original ?? '';
  const rows = codes.filter((r) => !unmappedOnly || !valueOf(r.sourceCode, r.accountId));
  const changed = Object.keys(changes).length;
  const busy = auto.isPending || save.isPending;
  const entity = data?.entity;
  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('maps.title', { code: entity?.code ?? '' })}</DialogTitle>
          <DialogDescription>{t('maps.description', { name: entity?.name ?? '' })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {isLoading && <LoadingState size="sm" />}
          {data && (
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="text-sm">{t('maps.summary', { mapped: data.mappedCount, unmapped: data.unmappedCount })}</p>
              <div className="flex flex-wrap items-center gap-3">
                <label className="flex items-center gap-2 text-sm">
                  <Checkbox checked={unmappedOnly} onCheckedChange={(v) => setUnmappedOnly(v === true)} />
                  {t('maps.unmappedOnly')}
                </label>
                {canEdit && data.unmappedCount > 0 && (
                  <Button variant="outline" size="sm" onClick={() => auto.mutate()} disabled={busy}><Wand2 aria-hidden />{t('maps.auto')}</Button>
                )}
              </div>
            </div>
          )}
          {data && codes.length === 0 && <p className="text-sm text-muted-foreground">{t('maps.empty')}</p>}
          {rows.length > 0 && (
            <ScrollRegion label={t('maps.tableLabel', { code: entity?.code ?? '' })} className="relative rounded-md border border-border">
              <table className="w-full min-w-[36rem] text-sm">
                <thead className="bg-muted/50">
                  <tr>
                    <th scope="col" className="w-2/5 px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('maps.cols.code')}</th>
                    <th scope="col" className="px-2 py-1.5 text-left text-xs font-medium text-muted-foreground">{t('maps.cols.account')}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((r) => {
                    const value = valueOf(r.sourceCode, r.accountId);
                    return (
                      <tr key={r.sourceCode} className="border-t border-border align-top">
                        <td className="px-2 py-1.5">
                          <span className="font-medium">{r.sourceCode}</span>
                          {r.sourceName && <span className="block text-xs text-muted-foreground">{r.sourceName}</span>}
                          {r.lastPeriod && <span className="block text-xs text-muted-foreground">{t('maps.seen', { period: r.lastPeriod })}</span>}
                        </td>
                        <td className="px-2 py-1.5">
                          {canEdit ? (
                            <ComboboxFilter label={t('maps.accountFor', { code: r.sourceCode })} value={value} options={options} allLabel={t('maps.placeholder')}
                              loading={accounts.isLoading} className="w-full"
                              onChange={(v) => setChanges((prev) => {
                                const next = { ...prev };
                                if (v === (r.accountId ?? '')) delete next[r.sourceCode];
                                else next[r.sourceCode] = v;
                                return next;
                              })} />
                          ) : (
                            <span className={value ? '' : 'text-warning-text'}>
                              {value ? options.find((o) => o.value === value)?.label ?? `${r.accountNumber ?? ''} ${r.accountName ?? ''}` : t('maps.placeholder')}
                            </span>
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </ScrollRegion>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          {changed > 0 && <span className="mr-auto self-center text-sm text-muted-foreground">{t('maps.changed', { count: changed })}</span>}
          <Button variant="outline" onClick={onClose} disabled={busy}>{t('common.close')}</Button>
          {canEdit && <Button onClick={() => save.mutate()} disabled={changed === 0 || busy}>{t('maps.save')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
