/** Papan kanban: sirkuit dengan kartunya, pindai kartu (kosong/isi), buat pengisian untuk kartu kosong. */
import { useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, ScanLine } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatNumber } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DocumentLink, StatusBadge } from '@/components/shared';
import { NONE_VALUE } from '../sales/dialog-classes-b';
import { useWarehouseOptions } from '../toll/common';
import { useDebounced } from '../lotbin/common';
import { CircuitForm } from './CircuitDialogs';
import { ALERT_TONE, CARD_CLASS, KB_BASE, errorMessage, supplyText, type Circuit } from './common';

interface BoardResult {
  data: Circuit[];
  summary: { circuits: number; emptyCards: number; inProcessCards: number; critical: number };
}

export default function BoardTab({ canEdit, onOpen }: { canEdit: boolean; onOpen: (circuitId: string) => void }) {
  const { t } = useTranslation('kanban');
  const queryClient = useQueryClient();
  const { data: warehouses } = useWarehouseOptions();
  const [warehouseId, setWarehouseId] = useState('');
  const [searchInput, setSearchInput] = useState('');
  const search = useDebounced(searchInput.trim());
  const [needsOnly, setNeedsOnly] = useState(false);
  const [creating, setCreating] = useState(false);
  const [scanMode, setScanMode] = useState<'empty' | 'fill'>('empty');
  const [scanCode, setScanCode] = useState('');
  const params = { warehouseId: warehouseId || undefined, search: search || undefined, alert: needsOnly ? 'Replenish' : undefined };
  const query = useQuery({
    queryKey: ['kanban', 'board', params],
    queryFn: async () => (await api.get<BoardResult>(`${KB_BASE}/circuits`, { params })).data,
    placeholderData: keepPreviousData,
  });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['kanban'] });
  const scan = useMutation({
    mutationFn: async () => (await api.post<{ code: string; action: string }>(`${KB_BASE}/scan`, { code: scanCode.trim(), action: scanMode })).data,
    onSuccess: (r) => { toast.success(t(r.action === 'fill' ? 'actions.filled' : 'actions.emptied', { code: r.code })); setScanCode(''); refresh(); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const replenish = useMutation({
    mutationFn: async (id: string) => (await api.post<{ replenishment: { number: string; documentNumber: string } }>(`${KB_BASE}/circuits/${id}/replenish`)).data,
    onSuccess: (r) => { toast.success(t('actions.replenishedDoc', { number: r.replenishment.number, doc: r.replenishment.documentNumber })); refresh(); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const summary = query.data?.summary;
  return (
    <div className="space-y-4">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('board.hint')}</p>
      {canEdit && (
        <section aria-label={t('scan.title')} className="flex flex-wrap items-end gap-2 rounded-md border border-border p-3">
          <div className="flex gap-1 rounded-md border border-border p-0.5" role="group" aria-label={t('scan.mode')}>
            {(['empty', 'fill'] as const).map((m) => (
              <button key={m} type="button" aria-pressed={scanMode === m} onClick={() => setScanMode(m)}
                className={cn('rounded-sm px-3 py-1.5 text-sm transition-colors', scanMode === m ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground')}>
                {t(`scan.${m}`)}
              </button>
            ))}
          </div>
          <form className="flex min-w-0 flex-1 gap-2" onSubmit={(e) => { e.preventDefault(); if (scanCode.trim()) scan.mutate(); }}>
            <Input className="min-w-0 flex-1 font-mono sm:max-w-xs" value={scanCode} onChange={(e) => setScanCode(e.target.value)}
              placeholder={t('scan.placeholder')} aria-label={t('scan.title')} />
            <Button type="submit" variant="outline" disabled={!scanCode.trim() || scan.isPending}><ScanLine aria-hidden />{t('scan.submit')}</Button>
          </form>
        </section>
      )}
      <div className="flex flex-wrap items-center gap-3">
        <div className="w-full sm:w-56">
          <Select value={warehouseId || NONE_VALUE} onValueChange={(v) => setWarehouseId(v === NONE_VALUE ? '' : v)}>
            <SelectTrigger aria-label={t('common.warehouse')}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE_VALUE}>{t('common.allWarehouses')}</SelectItem>
              {(warehouses ?? []).map((w) => <SelectItem key={w.value} value={w.value}>{w.label}</SelectItem>)}
            </SelectContent>
          </Select>
        </div>
        <Input type="search" className="w-full sm:w-64" value={searchInput} onChange={(e) => setSearchInput(e.target.value)}
          placeholder={t('board.searchPlaceholder')} aria-label={t('common.search')} />
        <label className="flex items-center gap-2 text-sm">
          <Checkbox checked={needsOnly} onCheckedChange={(v) => setNeedsOnly(v === true)} />{t('board.needsOnly')}
        </label>
        {canEdit && <Button className="sm:ml-auto" onClick={() => setCreating(true)}><Plus aria-hidden />{t('board.add')}</Button>}
      </div>
      {summary && (
        <p className="text-sm text-muted-foreground">
          {t('board.summary', { circuits: summary.circuits, empty: summary.emptyCards, inProcess: summary.inProcessCards })}
          {summary.critical > 0 && <span className="ml-1 font-medium text-danger-text">{t('board.critical', { count: summary.critical })}</span>}
        </p>
      )}
      <ul className="grid grid-cols-1 gap-3 lg:grid-cols-2" aria-label={t('board.listLabel')}>
        {(query.data?.data ?? []).map((c) => (
          <li key={c.id} className={cn('space-y-3 rounded-lg border border-border bg-card p-3', c.alert === 'Critical' && 'border-danger-text', !c.isActive && 'opacity-60')}>
            <div className="flex items-start justify-between gap-2">
              <div className="min-w-0">
                <DocumentLink onClick={() => onOpen(c.id)}>{c.code}</DocumentLink>
                <p className="truncate font-medium">{c.itemName}</p>
                <p className="truncate text-xs text-muted-foreground">{c.warehouseName} · {supplyText(c, t)}</p>
              </div>
              <StatusBadge status={c.alert} label={t(`alert.${c.alert}`)} tone={ALERT_TONE[c.alert]} />
            </div>
            <ul className="flex flex-wrap gap-1.5" aria-label={t('board.cardsOf', { code: c.code })}>
              {c.cards.map((k) => (
                <li key={k.id} title={`${k.code} · ${t(`cardStatus.${k.status}`)}`}
                  className={cn('min-w-9 rounded border px-1.5 py-1 text-center font-mono text-xs', CARD_CLASS[k.status])}>
                  {k.cardNo}<span className="sr-only"> {t(`cardStatus.${k.status}`)}</span>
                </li>
              ))}
            </ul>
            <div className="flex flex-wrap items-center justify-between gap-2 text-sm">
              <span className="text-muted-foreground">
                {t('board.line', { container: formatNumber(c.containerQty, { maxDecimals: 3 }), unit: c.unit, full: c.full, total: c.cardCount,
                  stock: formatNumber(c.stock, { maxDecimals: 3 }) })}
              </span>
              {canEdit && c.empty > 0 && c.isActive && (
                <Button size="sm" disabled={replenish.isPending} onClick={() => replenish.mutate(c.id)}>{t('actions.replenish', { count: c.empty })}</Button>
              )}
            </div>
          </li>
        ))}
      </ul>
      {!query.isLoading && (query.data?.data.length ?? 0) === 0 && (
        <p className="rounded-md border border-dashed border-border px-3 py-8 text-center text-sm text-muted-foreground">{t('board.empty')}</p>
      )}
      {creating && <CircuitForm circuit={null} onClose={() => setCreating(false)} onSaved={(id) => { setCreating(false); onOpen(id); }} />}
    </div>
  );
}
