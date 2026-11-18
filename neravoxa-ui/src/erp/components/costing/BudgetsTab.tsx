/** Anggaran: daftar per tahun fiskal, editor akun × pusat biaya × bulan, setujui/buka, dan anggaran vs realisasi. */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Copy, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatRupiah } from '@/lib/format';
import { cap } from '@/lib/permissions';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, Field, StatusBadge } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import {
  CA_BASE, errorMessage, num, periodLabel, useCostCenters, usePlAccounts,
  type BudgetDetail, type BudgetSummary, type VsActual,
} from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const NO_CC = '__none__';

export default function BudgetsTab({ canEdit, openId, onOpen }: { canEdit: boolean; openId: string | null; onOpen: (id: string | null) => void }) {
  const { t } = useTranslation('costing');
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<string | null>(null);
  const { data: budgets, isLoading } = useQuery({
    queryKey: ['cost-accounting', 'budgets'],
    queryFn: async () => (await api.get<BudgetSummary[]>(`${CA_BASE}/budgets`)).data,
  });
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-sm text-muted-foreground">{t('budgets.hint')}</p>
        {canEdit && <Button onClick={() => setCreating(true)}><Plus aria-hidden />{t('budgets.create')}</Button>}
      </div>
      <div className="grid gap-3 md:grid-cols-2 xl:grid-cols-3">
        {(budgets ?? []).map((b) => (
          <button key={b.id} type="button" onClick={() => onOpen(b.id)}
            className={cn('rounded-md border p-3 text-left transition-colors hover:bg-muted/40', openId === b.id ? 'border-primary bg-primary-subtle/30' : 'border-border')}>
            <span className="flex items-center justify-between gap-2">
              <span className="font-medium">{b.name}</span>
              <StatusBadge status={b.status} label={t(`budgets.status.${b.status}`)} tone={b.status === 'Approved' ? 'success' : 'neutral'} />
            </span>
            <span className="mt-1 block text-xs text-muted-foreground">{t('budgets.fy', { name: b.fiscalYearName })}</span>
            <span className="mt-2 block text-sm">{t('budgets.expense')} <span className="num font-medium">{formatRupiah(b.expenseTotal)}</span></span>
            {num(b.revenueTotal) > 0 && <span className="block text-sm">{t('budgets.revenue')} <span className="num">{formatRupiah(b.revenueTotal)}</span></span>}
          </button>
        ))}
        {!isLoading && (budgets?.length ?? 0) === 0 && <p className="text-sm text-muted-foreground">{t('budgets.empty')}</p>}
      </div>
      {openId && <VsActualPanel id={openId} canEdit={canEdit} onEdit={() => setEditing(openId)} onDeleted={() => onOpen(null)} />}
      {creating && <CreateDialog budgets={budgets ?? []} onClose={() => setCreating(false)} onCreated={(id) => { setCreating(false); onOpen(id); setEditing(id); }} />}
      {editing && <EditorDialog id={editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function CreateDialog({ budgets, onClose, onCreated }: { budgets: BudgetSummary[]; onClose: () => void; onCreated: (id: string) => void }) {
  const { t } = useTranslation('costing');
  const queryClient = useQueryClient();
  const { data: years } = useQuery({
    queryKey: ['fiscal-years'],
    queryFn: async () => {
      const res = await api.get('/fiscal-years');
      return (Array.isArray(res.data) ? res.data : res.data.data ?? []) as Array<{ id: string; name: string; isClosed: boolean }>;
    },
  });
  const [f, setF] = useState({ fiscalYearId: '', name: '', copyFromId: '' });
  const [error, setError] = useState('');
  const fy = f.fiscalYearId || years?.find((y) => !y.isClosed)?.id || '';
  const create = useMutation({
    mutationFn: async () => (await api.post<BudgetDetail>(`${CA_BASE}/budgets`, { fiscalYearId: fy, name: f.name.trim(), copyFromId: f.copyFromId || null })).data,
    onSuccess: (b) => { toast.success(t('budgets.created')); queryClient.invalidateQueries({ queryKey: ['cost-accounting', 'budgets'] }); onCreated(b.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !create.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('budgets.create')}</DialogTitle>
          <DialogDescription>{t('budgets.createDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('budgets.fiscalYear')} required>
            {(control) => (
              <Select value={fy} onValueChange={(v) => setF({ ...f, fiscalYearId: v })}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>{(years ?? []).map((y) => <SelectItem key={y.id} value={y.id}>{y.name}</SelectItem>)}</SelectContent>
              </Select>
            )}
          </Field>
          <Field label={t('budgets.name')} required><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} placeholder={t('budgets.namePlaceholder')} /></Field>
          <Field label={t('budgets.copyFrom')} hint={t('budgets.copyFromHint')}>
            {(control) => (
              <Select value={f.copyFromId || '__none__'} onValueChange={(v) => setF({ ...f, copyFromId: v === '__none__' ? '' : v })}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value="__none__">{t('budgets.empty_start')}</SelectItem>
                  {budgets.map((b) => <SelectItem key={b.id} value={b.id}>{b.fiscalYearName} · {b.name}</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={create.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => create.mutate()} disabled={!fy || !f.name.trim() || create.isPending}>{t('budgets.create')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

interface EditRow {
  key: string;
  accountId: string;
  costCenterId: string;
  amounts: Record<string, string>;
}

function EditorDialog({ id, onClose }: { id: string; onClose: () => void }) {
  const { t, i18n } = useTranslation('costing');
  const queryClient = useQueryClient();
  const { data: budget } = useQuery({ queryKey: ['cost-accounting', 'budget', id], queryFn: async () => (await api.get<BudgetDetail>(`${CA_BASE}/budgets/${id}`)).data });
  const { data: accounts } = usePlAccounts();
  const { data: centers } = useCostCenters(true);
  const [rows, setRows] = useState<EditRow[] | null>(null);
  const [annual, setAnnual] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  if (budget && rows === null) {
    setRows(budget.rows.map((r) => ({ key: `${r.accountId}|${r.costCenterId ?? ''}`, accountId: r.accountId, costCenterId: r.costCenterId ?? '',
      amounts: Object.fromEntries(Object.entries(r.amounts).map(([p, v]) => [p, String(num(v))])) })));
  }
  const periods = budget?.periods ?? [];
  const accountOptions = useMemo(() => (accounts ?? []).map((a) => ({ value: a.id, label: `${a.accountNumber} · ${a.name}` })), [accounts]);
  const setRow = (key: string, patch: Partial<EditRow>) => setRows((rs) => (rs ?? []).map((r) => (r.key === key ? { ...r, ...patch } : r)));
  const spread = (r: EditRow) => {
    const total = Number(annual[r.key] || 0);
    if (!periods.length) return;
    const each = Math.floor((total / periods.length) * 100) / 100;
    const last = Math.round((total - each * (periods.length - 1)) * 100) / 100;
    setRow(r.key, { amounts: Object.fromEntries(periods.map((p, i) => [p, String(i === periods.length - 1 ? last : each)])) });
  };
  const save = useMutation({
    mutationFn: async () => (await api.put<BudgetDetail>(`${CA_BASE}/budgets/${id}`, {
      notes: budget?.notes ?? null,
      rows: (rows ?? []).filter((r) => r.accountId).map((r) => ({ accountId: r.accountId, costCenterId: r.costCenterId || null,
        amounts: Object.fromEntries(Object.entries(r.amounts).filter(([, v]) => v !== '' && Number(v) !== 0).map(([p, v]) => [p, Number(v)])) })),
    })).data,
    onSuccess: () => { toast.success(t('budgets.saved')); queryClient.invalidateQueries({ queryKey: ['cost-accounting'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const rowTotal = (r: EditRow) => periods.reduce((s, p) => s + Number(r.amounts[p] || 0), 0);
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{budget ? `${budget.name} · ${budget.fiscalYearName}` : t('budgets.loading')}</DialogTitle>
          <DialogDescription>{t('budgets.editorDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <ScrollRegion label={t('budgets.editorTable')} className="border border-border">
            <table className="w-full min-w-[1100px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} sticky left-0 z-10 min-w-64 bg-muted text-left`}>{t('budgets.cols.account')}</th>
                  <th className={`${th} min-w-60 text-left`}>{t('budgets.cols.annual')}</th>
                  {periods.map((p) => <th key={p} className={`${th} min-w-24 text-right`}>{periodLabel(p, i18n.language)}</th>)}
                  <th className={`${th} text-right`}>{t('budgets.cols.total')}</th>
                  <th className={`${th} w-10`}><span className="sr-only">{t('budgets.cols.actions')}</span></th>
                </tr>
              </thead>
              <tbody>
                {(rows ?? []).map((r, idx) => (
                  <tr key={r.key} className="border-t border-border align-top">
                    <td className="sticky left-0 z-10 space-y-1 bg-card px-2 py-1.5">
                      <ComboboxField label={t('budgets.rowAccount', { n: idx + 1 })} value={r.accountId} options={accountOptions}
                        onChange={(v) => setRow(r.key, { accountId: v })} placeholder={t('budgets.accountPlaceholder')} />
                      <Select value={r.costCenterId || NO_CC} onValueChange={(v) => setRow(r.key, { costCenterId: v === NO_CC ? '' : v })}>
                        <SelectTrigger aria-label={t('budgets.rowCostCenter', { n: idx + 1 })}><SelectValue /></SelectTrigger>
                        <SelectContent>
                          <SelectItem value={NO_CC}>{t('budgets.allCostCenters')}</SelectItem>
                          {(centers ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name}</SelectItem>)}
                        </SelectContent>
                      </Select>
                    </td>
                    <td className="px-2 py-1.5">
                      <div className="flex gap-1">
                        <NumberInput aria-label={t('budgets.annualFor', { n: idx + 1 })} min={0} step="any" className="num min-w-36 text-right"
                          value={annual[r.key] ?? ''} onChange={(e) => setAnnual((a) => ({ ...a, [r.key]: e.target.value }))} />
                        <Button size="sm" variant="outline" onClick={() => spread(r)} disabled={!annual[r.key]}>{t('budgets.spread')}</Button>
                      </div>
                    </td>
                    {periods.map((p) => (
                      <td key={p} className="px-1 py-1.5">
                        <NumberInput aria-label={`${t('budgets.rowAccount', { n: idx + 1 })} ${p}`} step="any" className="num px-1 text-right"
                          value={r.amounts[p] ?? ''} onChange={(e) => setRow(r.key, { amounts: { ...r.amounts, [p]: e.target.value } })} />
                      </td>
                    ))}
                    <td className="num px-2 py-1.5 text-right font-medium">{formatRupiah(rowTotal(r))}</td>
                    <td className="px-1 py-1.5">
                      <Button variant="ghost" size="icon" aria-label={t('budgets.removeRow', { n: idx + 1 })}
                        onClick={() => setRows((rs) => (rs ?? []).filter((x) => x.key !== r.key))}><Trash2 aria-hidden /></Button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </ScrollRegion>
          <div>
            <Button variant="outline" size="sm" onClick={() => setRows((rs) => [...(rs ?? []), { key: Math.random().toString(36).slice(2), accountId: '', costCenterId: '', amounts: {} }])}>
              <Plus aria-hidden />{t('budgets.addRow')}
            </Button>
          </div>
          <p className="text-xs text-muted-foreground">{t('budgets.editorHint')}</p>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={save.isPending || !rows}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function VsActualPanel({ id, canEdit, onEdit, onDeleted }: { id: string; canEdit: boolean; onEdit: () => void; onDeleted: () => void }) {
  const { t, i18n } = useTranslation('costing');
  const queryClient = useQueryClient();
  const [upTo, setUpTo] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const { data, error } = useQuery({
    queryKey: ['cost-accounting', 'vs-actual', id, upTo],
    queryFn: async () => (await api.get<VsActual>(`${CA_BASE}/budgets/${id}/vs-actual`, { params: { upTo: upTo || undefined } })).data,
  });
  const decide = cap('approval.decide');
  const act = useMutation({
    mutationFn: async (action: 'approve' | 'reopen' | 'delete') => (action === 'delete' ? api.delete(`${CA_BASE}/budgets/${id}`) : api.post(`${CA_BASE}/budgets/${id}/${action}`)),
    onSuccess: (_d, action) => {
      toast.success(t(`budgets.done.${action}`));
      queryClient.invalidateQueries({ queryKey: ['cost-accounting'] });
      if (action === 'delete') onDeleted();
    },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  if (error) return <FormError message={errorMessage(error, t('common.failed'))} />;
  if (!data) return null;
  const used = num(data.expenseBudgetToDate) ? (num(data.expenseActualToDate) / num(data.expenseBudgetToDate)) * 100 : null;
  return (
    <section aria-label={t('vs.title')} className="space-y-3 rounded-md border border-border p-3">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h3 className="text-base font-medium">{t('vs.title')} · {data.name}</h3>
          <p className="text-sm text-muted-foreground">
            {t('vs.summary', { budget: formatRupiah(data.expenseBudgetToDate), actual: formatRupiah(data.expenseActualToDate) })}
            {used !== null && <span className={cn('ml-1 font-medium', used > 100 && 'text-danger-text')}>({used.toFixed(1)}%)</span>}
          </p>
        </div>
        <div className="flex flex-wrap items-end gap-2">
          <Field label={t('vs.upTo')} className="w-36">
            {(control) => (
              <Select value={upTo || data.upTo} onValueChange={setUpTo}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>{data.periods.map((p) => <SelectItem key={p} value={p}>{periodLabel(p, i18n.language)}</SelectItem>)}</SelectContent>
              </Select>
            )}
          </Field>
          {canEdit && data.status === 'Draft' && <Button variant="outline" onClick={onEdit}>{t('budgets.edit')}</Button>}
          {decide && data.status === 'Draft' && <Button onClick={() => act.mutate('approve')} disabled={act.isPending}>{t('budgets.approve')}</Button>}
          {decide && data.status === 'Approved' && <Button variant="outline" onClick={() => act.mutate('reopen')} disabled={act.isPending}>{t('budgets.reopen')}</Button>}
          {canEdit && data.status === 'Draft' && <Button variant="ghost" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('budgets.delete')}</Button>}
        </div>
      </div>
      {data.status === 'Approved' && <p className="flex items-center gap-1 text-xs text-muted-foreground"><Copy className="size-3" aria-hidden />{t('vs.approvedNote', { name: data.approvedByName ?? '—' })}</p>}
      <ScrollRegion label={t('vs.tableLabel')} className="border border-border">
        <table className="w-full min-w-[760px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('budgets.cols.account')}</th>
              <th className={`${th} text-right`}>{t('vs.budget')}</th>
              <th className={`${th} text-right`}>{t('vs.actual')}</th>
              <th className={`${th} text-right`}>{t('vs.variance')}</th>
              <th className={`${th} w-48 text-left`}>{t('vs.used')}</th>
            </tr>
          </thead>
          <tbody>
            {data.rows.map((r) => {
              const pct = r.usedPct == null ? null : num(r.usedPct);
              return (
                <tr key={`${r.accountId}|${r.costCenterId ?? ''}`} className="border-t border-border">
                  <td className="px-2 py-1.5">
                    <span className="font-mono text-xs text-muted-foreground">{r.accountNumber}</span> {r.accountName}
                    <span className="block text-xs text-muted-foreground">{r.costCenterId ? `${r.costCenterCode} · ${r.costCenterName}` : t('budgets.allCostCenters')}</span>
                  </td>
                  <td className="num px-2 py-1.5 text-right">{formatRupiah(r.budgetToDate)}</td>
                  <td className="num px-2 py-1.5 text-right">{formatRupiah(r.actualToDate)}</td>
                  <td className={cn('num px-2 py-1.5 text-right', r.isOver && 'font-medium text-danger-text')}>{formatRupiah(r.variance)}</td>
                  <td className="px-2 py-1.5">
                    {pct === null ? <span className="text-muted-foreground">—</span> : (
                      <div className="flex items-center gap-2">
                        <div className="h-2 flex-1 overflow-hidden rounded-full bg-muted" aria-hidden>
                          <div className={cn('h-full rounded-full', r.isOver ? 'bg-danger' : 'bg-primary')} style={{ width: `${Math.min(100, Math.max(0, pct))}%` }} />
                        </div>
                        <span className={cn('num w-14 text-right text-xs', r.isOver && 'text-danger-text')}>{pct.toFixed(1)}%</span>
                      </div>
                    )}
                    {r.isOver && <span className="sr-only">{t(`vs.over.${r.rootType}`)}</span>}
                  </td>
                </tr>
              );
            })}
            {data.rows.length === 0 && <tr><td colSpan={5} className="px-2 py-6 text-center text-muted-foreground">{t('vs.empty')}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
      <p className="text-xs text-muted-foreground">{t('vs.hint')}</p>
      <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('budgets.deleteConfirm')} description={data.name}
        confirmLabel={t('budgets.delete')} loading={act.isPending} onConfirm={() => { act.mutate('delete'); }} />
    </section>
  );
}
