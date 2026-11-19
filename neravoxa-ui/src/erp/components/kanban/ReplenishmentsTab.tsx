/** Daftar pengisian kanban beserta status dokumennya (SPK/SPP/transfer); terima atau batalkan. */
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatNumber } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DocumentLink, StatusBadge } from '@/components/shared';
import { ScrollRegion } from '../sales/dialog-parts-b';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { useDebounced } from '../lotbin/common';
import { KB_BASE, REP_TONE, documentHref, errorMessage, type Replenishment } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const STATUSES = ['Open', 'Received', 'Cancelled'] as const;

export default function ReplenishmentsTab({ canEdit, onOpenCircuit }: { canEdit: boolean; onOpenCircuit: (id: string) => void }) {
  const { t } = useTranslation('kanban');
  const queryClient = useQueryClient();
  const [status, setStatus] = useState<string>('Open');
  const [searchInput, setSearchInput] = useState('');
  const search = useDebounced(searchInput.trim());
  const params = { status: status || undefined, search: search || undefined };
  const query = useQuery({
    queryKey: ['kanban', 'replenishments', params],
    queryFn: async () => (await api.get<{ data: Replenishment[] }>(`${KB_BASE}/replenishments`, { params })).data,
    placeholderData: keepPreviousData,
  });
  const act = useMutation({
    mutationFn: async ({ r, kind }: { r: Replenishment; kind: 'receive' | 'cancel' }) => {
      await api.post(`${KB_BASE}/replenishments/${r.id}/${kind}`);
      return { r, kind };
    },
    onSuccess: ({ r, kind }) => {
      toast.success(t(kind === 'receive' ? 'actions.received' : 'actions.cancelled', { number: r.number }));
      queryClient.invalidateQueries({ queryKey: ['kanban'] });
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const rows = query.data?.data ?? [];
  return (
    <div className="space-y-3">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('reps.hint')}</p>
      <div className="flex flex-wrap items-center gap-3">
        <div className="w-full sm:w-48">
          <Select value={status || NONE_VALUE} onValueChange={(v) => setStatus(v === NONE_VALUE ? '' : v)}>
            <SelectTrigger aria-label={t('reps.cols.status')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE_VALUE}>{t('reps.allStatuses')}</SelectItem>
              {STATUSES.map((s) => <SelectItem key={s} value={s}>{t(`repStatus.${s}`)}</SelectItem>)}
            </SelectContent>
          </Select>
        </div>
        <Input type="search" className="w-full sm:w-72" value={searchInput} onChange={(e) => setSearchInput(e.target.value)}
          placeholder={t('reps.searchPlaceholder')} aria-label={t('common.search')} />
      </div>
      <ScrollRegion label={t('reps.tableLabel')} className="relative rounded-md border border-border">
        <table className="w-full min-w-[820px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('reps.cols.number')}</th>
              <th className={`${th} text-left`}>{t('reps.cols.circuit')}</th>
              <th className={`${th} text-left`}>{t('reps.cols.document')}</th>
              <th className={`${th} text-right`}>{t('reps.cols.qty')}</th>
              <th className={`${th} text-left`}>{t('reps.cols.status')}</th>
              <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.id} className="border-t border-border">
                <td className="px-2 py-1.5 font-mono text-xs">{r.number}<span className="block font-sans text-muted-foreground">{formatDate(r.date)}</span></td>
                <td className="px-2 py-1.5"><DocumentLink onClick={() => onOpenCircuit(r.circuitId)}>{r.circuitCode}</DocumentLink>
                  <span className="block text-xs text-muted-foreground">{r.itemName} · {r.warehouseName}</span></td>
                <td className="px-2 py-1.5"><Link className="text-primary underline-offset-2 hover:underline" to={documentHref(r)}>{r.documentNumber}</Link>
                  <span className="block text-xs text-muted-foreground">{t(`docTypes.${r.documentType}`)}{r.documentStatus
                    ? ` · ${t(`docStatus.${r.documentStatus}`, { defaultValue: r.documentStatus })}` : ''}</span></td>
                <td className="num px-2 py-1.5 text-right">{formatNumber(r.quantity, { maxDecimals: 3 })} {r.unit}
                  <span className="block text-xs text-muted-foreground">{t('reps.cards', { count: r.cardCount })}</span></td>
                <td className="px-2 py-1.5"><StatusBadge status={r.status} label={t(`repStatus.${r.status}`)} tone={REP_TONE[r.status]} /></td>
                <td className="whitespace-nowrap px-2 py-1.5 text-right">
                  {canEdit && r.status === 'Open' && (
                    <>
                      <Button size="sm" variant="outline" disabled={act.isPending} onClick={() => act.mutate({ r, kind: 'receive' })}>{t('actions.receive')}</Button>
                      <Button size="sm" variant="ghost" className="ml-1" disabled={act.isPending} onClick={() => act.mutate({ r, kind: 'cancel' })}>{t('actions.cancel')}</Button>
                    </>
                  )}
                </td>
              </tr>
            ))}
            {!query.isLoading && rows.length === 0 && <tr><td colSpan={6} className="px-2 py-8 text-center text-muted-foreground">{t('reps.empty')}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
    </div>
  );
}
