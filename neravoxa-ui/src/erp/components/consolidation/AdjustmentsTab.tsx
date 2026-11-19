/**
 * Penyesuaian konsolidasi per periode: daftar jurnal manual (eliminasi, penyesuaian, reklasifikasi) dengan barisnya, buat jurnal
 * seimbang pada akun grup atau baris khusus (goodwill, KNP, selisih penjabaran, atribusi laba KNP), hapus selama periode belum final.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2, X } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDateTime } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ComboboxFilter, ConfirmDialog, Field, LoadingState, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { NONE_VALUE, dialogShellClass } from '../sales/dialog-classes-b';
import PeriodField from './PeriodField';
import { LinesTable } from './WorksheetTab';
import {
  KINDS, KON_BASE, SPECIAL_LINES, amt, errorMessage, useEntities, useGroupAccounts,
  type AdjKind, type Adjustment, type Entity, type PeriodStatus, type WsLine,
} from './common';

type AdjResponse = { period: string; status: PeriodStatus; data: Adjustment[] };

export default function AdjustmentsTab({ period, onPeriod, canEdit }: { period: string; onPeriod: (p: string) => void; canEdit: boolean }) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey: ['consolidation', 'adjustments', period],
    queryFn: async () => (await api.get<AdjResponse>(`${KON_BASE}/adjustments`, { params: { period } })).data,
  });
  const entities = useEntities();
  const [creating, setCreating] = useState(false);
  const [deleting, setDeleting] = useState<Adjustment | null>(null);
  const locked = query.data?.status === 'Final';
  const editable = canEdit && !locked;
  const special = (k: string) => t(`special.${k}`);
  const remove = useMutation({
    mutationFn: async (a: Adjustment) => api.delete(`${KON_BASE}/adjustments/${a.id}`),
    onSuccess: () => { setDeleting(null); queryClient.invalidateQueries({ queryKey: ['consolidation'] }); toast.success(t('adj.deleted')); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const toLines = (a: Adjustment): WsLine[] => a.lines.map((l) => ({
    key: l.specialLine ? `@${l.specialLine}` : l.accountId ?? '', accountNumber: l.accountNumber, name: l.accountName ?? '', debit: l.debit,
    credit: l.credit, description: l.description,
  }));
  const rows = query.data?.data ?? [];
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-end gap-3">
        <PeriodField period={period} onChange={onPeriod} />
        {query.data && <StatusBadge status={query.data.status} label={t(`status.${query.data.status}`)} tone={locked ? 'success' : 'info'} />}
        {editable && <Button className="sm:ml-auto" onClick={() => setCreating(true)}><Plus aria-hidden />{t('adj.create')}</Button>}
      </div>
      <p className="max-w-3xl text-sm text-muted-foreground">{t('adj.hint')}</p>
      {locked && <p role="status" className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('adj.locked')}</p>}
      {query.isLoading && <LoadingState size="sm" />}
      {query.data && rows.length === 0 && <p className="text-sm text-muted-foreground">{t('adj.empty')}</p>}
      <ul className="space-y-3" aria-label={t('adj.tableLabel', { period })}>
        {rows.map((a) => (
          <li key={a.id} className="rounded-md border border-border p-3">
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div className="min-w-0">
                <p className="flex flex-wrap items-center gap-2 text-sm">
                  <span className="font-semibold">{a.number}</span>
                  <StatusBadge status={a.kind} label={t(`kind.${a.kind}`)} tone="neutral" />
                  {a.entityCode && <span className="text-muted-foreground">{a.entityCode}</span>}
                </p>
                <p className="break-words text-sm">{a.description}</p>
                <p className="text-xs text-muted-foreground">{a.createdByName ?? '—'} · {formatDateTime(a.createdAt)} · {t('adj.cols.total')} {amt(a.total)}</p>
              </div>
              {editable && (
                <Button variant="ghost" size="sm" className="text-danger-text" onClick={() => setDeleting(a)}>
                  <Trash2 aria-hidden />{t('adj.delete')}<span className="sr-only"> {a.number}</span>
                </Button>
              )}
            </div>
            <LinesTable lines={toLines(a)} label={t('adj.linesLabel', { number: a.number })} special={special} />
          </li>
        ))}
      </ul>
      {creating && <CreateAdjustmentDialog period={period} entities={entities.data ?? []} onClose={() => setCreating(false)} />}
      <ConfirmDialog open={!!deleting} onOpenChange={(o) => !o && setDeleting(null)} tone="danger"
        title={t('adj.deleteTitle', { number: deleting?.number ?? '' })} description={t('adj.deleteDescription')} confirmLabel={t('adj.delete')}
        loading={remove.isPending} onConfirm={() => { if (deleting) remove.mutate(deleting); }} />
    </div>
  );
}

type DraftLine = { target: string; description: string; debit: string; credit: string };
const emptyLine = (): DraftLine => ({ target: '', description: '', debit: '', credit: '' });

function CreateAdjustmentDialog({ period, entities, onClose }: { period: string; entities: Entity[]; onClose: () => void }) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const accounts = useGroupAccounts();
  const options = useMemo(() => [
    ...SPECIAL_LINES.map((s) => ({ value: `@${s}`, label: t(`special.${s}`), hint: t('adj.special') })),
    ...(accounts.data ?? []).map((a) => ({ value: a.id, label: `${a.accountNumber} ${a.name}`, hint: t(`section.${a.rootType}`) })),
  ], [accounts.data, t]);
  const [f, setF] = useState({ kind: 'Elimination' as AdjKind, description: '', entityId: '' });
  const [lines, setLines] = useState<DraftLine[]>([emptyLine(), emptyLine()]);
  const [error, setError] = useState('');
  const debit = lines.reduce((s, l) => s + (Number(l.debit) || 0), 0);
  const credit = lines.reduce((s, l) => s + (Number(l.credit) || 0), 0);
  const linesOk = lines.every((l) => l.target && ((Number(l.debit) > 0) !== (Number(l.credit) > 0)));
  const balanced = Math.round(debit * 100) === Math.round(credit * 100) && debit > 0;
  const ok = f.description.trim() && lines.length >= 2 && linesOk && balanced;
  const save = useMutation({
    mutationFn: async () => (await api.post<Adjustment>(`${KON_BASE}/adjustments`, {
      period, kind: f.kind, description: f.description, entityId: f.entityId || null,
      lines: lines.map((l) => ({
        accountId: l.target.startsWith('@') ? null : l.target, specialLine: l.target.startsWith('@') ? l.target.slice(1) : null,
        description: l.description || null, debit: Number(l.debit) || 0, credit: Number(l.credit) || 0,
      })),
    })).data,
    onSuccess: (a) => { queryClient.invalidateQueries({ queryKey: ['consolidation'] }); toast.success(t('adj.created', { number: a.number })); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const setLine = (i: number, patch: Partial<DraftLine>) => setLines(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('adj.createTitle', { period })}</DialogTitle>
          <DialogDescription>{t('adj.createDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('adj.kind')} required>
              {(control) => (
                <Select value={f.kind} onValueChange={(v) => setF({ ...f, kind: v as AdjKind })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>{KINDS.map((k) => <SelectItem key={k} value={k}>{t(`kind.${k}`)}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('adj.entity')}>
              {(control) => (
                <Select value={f.entityId || NONE_VALUE} onValueChange={(v) => setF({ ...f, entityId: v === NONE_VALUE ? '' : v })}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value={NONE_VALUE}>{t('adj.noEntity')}</SelectItem>
                    {entities.map((e) => <SelectItem key={e.id} value={e.id}>{e.code} · {e.name}</SelectItem>)}
                  </SelectContent>
                </Select>
              )}
            </Field>
          </div>
          <Field label={t('adj.description')} required><Input value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} /></Field>
          <ol className="space-y-2">
            {lines.map((l, i) => (
              <li key={i} className="grid grid-cols-1 gap-2 rounded-md border border-border p-2 sm:grid-cols-[minmax(0,1fr)_8rem_8rem_auto] sm:items-start">
                <div className="min-w-0 space-y-2">
                  <ComboboxFilter label={t('adj.targetFor', { n: i + 1 })} value={l.target} options={options} allLabel={t('adj.targetPlaceholder')}
                    loading={accounts.isLoading} className="w-full" onChange={(v) => setLine(i, { target: v })} />
                  <Input aria-label={t('adj.lineDescription', { n: i + 1 })} placeholder={t('adj.lineDescription', { n: i + 1 })} value={l.description}
                    onChange={(e) => setLine(i, { description: e.target.value })} />
                </div>
                <NumberInput aria-label={t('adj.debitFor', { n: i + 1 })} placeholder={t('adj.debit')} min={0} step="any" value={l.debit}
                  onChange={(e) => setLine(i, { debit: e.target.value, credit: e.target.value ? '' : l.credit })} />
                <NumberInput aria-label={t('adj.creditFor', { n: i + 1 })} placeholder={t('adj.credit')} min={0} step="any" value={l.credit}
                  onChange={(e) => setLine(i, { credit: e.target.value, debit: e.target.value ? '' : l.debit })} />
                <Button variant="ghost" size="icon" aria-label={t('adj.removeLine', { n: i + 1 })} disabled={lines.length <= 2}
                  onClick={() => setLines(lines.filter((_, j) => j !== i))}><X aria-hidden /></Button>
              </li>
            ))}
          </ol>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <Button variant="outline" size="sm" onClick={() => setLines([...lines, emptyLine()])}><Plus aria-hidden />{t('adj.addLine')}</Button>
            <p className={cn('num text-sm', balanced ? 'text-success-text' : 'text-warning-text')}>
              {t('adj.totals', { debit: amt(debit), credit: amt(credit) })}{!balanced && ` · ${t('adj.unbalanced')}`}
            </p>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!ok || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
