/**
 * Penagihan proyek: rencana termin (nama, tanggal, nilai, aktivitas), status tagih, dan "Tagih" → invoice penjualan
 * (PPN/PPh/termin proyek; baris pendapatannya otomatis bertanda proyek). Termin yang sudah ditagih terkunci; invoice
 * yang dibatalkan di modul penjualan membuat termin bisa ditagih ulang.
 */
import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus, ReceiptText, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatRupiah } from '@/lib/format';
import { Link } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DateInput, Field, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { MILESTONE_TONE, PRJ_BASE, PRJ_KEY, errorMessage, n, todayIso, type Milestone, type ProjectDetail } from './common';

const NONE = '__none__';
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const toNum = (v: string) => Number(v.replace(',', '.'));

export default function BillingTab({ project: p, canEdit }: { project: ProjectDetail; canEdit: boolean }) {
  const { t } = useTranslation('project');
  const queryClient = useQueryClient();
  const [editing, setEditing] = useState<Milestone | 'new' | null>(null);
  const [invoicing, setInvoicing] = useState<Milestone | null>(null);
  const [removing, setRemoving] = useState<Milestone | null>(null);
  const [invoiceDate, setInvoiceDate] = useState(todayIso());
  const open = !['Closed', 'Cancelled'].includes(p.status);
  const canBill = p.canInvoice && ['Active', 'Completed'].includes(p.status);
  const planned = p.milestones.reduce((s, m) => s + n(m.amount), 0);
  const billed = p.milestones.filter((m) => m.status === 'Invoiced').reduce((s, m) => s + n(m.amount), 0);
  const refresh = () => queryClient.invalidateQueries({ queryKey: [PRJ_KEY] });

  const invoice = useMutation({
    mutationFn: async ({ m, date }: { m: Milestone; date: string }) =>
      (await api.post<{ invoiceNumber: string; grandTotal: number }>(`${PRJ_BASE}/${p.id}/milestones/${m.id}/invoice`, { date })).data,
    onSuccess: (d) => { toast.success(t('billing.invoiced', { number: d.invoiceNumber, total: formatRupiah(d.grandTotal) })); refresh(); },
  });
  const remove = useMutation({
    mutationFn: async (m: Milestone) => api.delete(`${PRJ_BASE}/${p.id}/milestones/${m.id}`),
    onSuccess: () => { toast.success(t('billing.deleted')); refresh(); },
  });

  return (
    <div className="space-y-4">
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
        {[
          ['contract', p.contractValue],
          ['planned', planned],
          ['billed', billed],
          ['remaining', n(p.contractValue) - billed],
        ].map(([k, v]) => (
          <div key={k as string} className="rounded-md border border-border p-3">
            <span className="block text-xs text-muted-foreground">{t(`billing.cards.${k}`)}</span>
            <span className={cn('num block text-lg font-semibold', k === 'remaining' && n(v as number) < 0 && 'text-danger-text')}>{formatRupiah(v as number)}</span>
          </div>
        ))}
      </div>
      {n(p.contractValue) > 0 && Math.abs(planned - n(p.contractValue)) > 0.5 && (
        <p className="text-sm text-warning-text">{t('billing.planMismatch', { planned: formatRupiah(planned), contract: formatRupiah(p.contractValue) })}</p>
      )}
      <div className="flex flex-wrap items-start justify-between gap-2">
        <p className="max-w-3xl text-sm text-muted-foreground">{t('billing.hint')}</p>
        {canEdit && open && <Button onClick={() => setEditing('new')}><Plus aria-hidden />{t('billing.add')}</Button>}
      </div>
      {!p.customerId && <p className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-text">{t('billing.noCustomer')}</p>}
      {p.milestones.length === 0 ? (
        <p className="rounded-md border border-dashed border-border p-6 text-center text-sm text-muted-foreground">{t('billing.empty')}</p>
      ) : (
        <ScrollRegion label={t('billing.tableLabel')} className="relative border border-border">
          <table className="w-full min-w-[46rem] text-sm">
            <thead className="bg-muted/50">
              <tr>
                <th scope="col" className={`${th} text-left`}>{t('billing.milestone')}</th>
                <th scope="col" className={`${th} text-left`}>{t('billing.plannedDate')}</th>
                <th scope="col" className={`${th} text-right`}>{t('billing.amount')}</th>
                <th scope="col" className={`${th} text-left`}>{t('billing.status')}</th>
                <th scope="col" className={`${th} text-right`}><span className="sr-only">{t('billing.actions')}</span></th>
              </tr>
            </thead>
            <tbody>
              {p.milestones.map((m) => {
                const locked = m.status === 'Invoiced';
                return (
                  <tr key={m.id} className="border-t border-border align-top">
                    <th scope="row" className="px-2 py-2 text-left font-normal">
                      <span className="block font-medium">{m.name}</span>
                      <span className="block text-xs text-muted-foreground">{m.activityCode ? `${m.activityCode}. ${m.activityName}` : t('tag.noActivity')}{m.notes ? ` · ${m.notes}` : ''}</span>
                    </th>
                    <td className={cn('px-2 py-2', m.overdue && 'font-medium text-danger-text')}>
                      {formatDate(m.plannedDate)}{m.overdue && <span className="block text-xs">{t('billing.overdue')}</span>}
                    </td>
                    <td className="num px-2 py-2 text-right">{formatRupiah(m.amount)}</td>
                    <td className="px-2 py-2">
                      <StatusBadge status={m.status} label={t(`milestoneStatus.${m.status}`)} tone={MILESTONE_TONE[m.status]} />
                      {m.invoiceNumber && (
                        <span className="mt-1 block text-xs">
                          <Link to={`/sales?invoice=${m.salesInvoiceId}`} className="font-mono text-primary underline-offset-2 hover:underline">{m.invoiceNumber}</Link>
                          {m.invoiceTotal != null && m.status === 'Invoiced' && <span className="text-muted-foreground"> · {formatRupiah(m.invoiceTotal)}</span>}
                        </span>
                      )}
                    </td>
                    <td className="px-2 py-2 text-right">
                      <div className="flex flex-wrap justify-end gap-1">
                        {!locked && canBill && (
                          <Button size="sm" onClick={() => { setInvoiceDate(todayIso()); setInvoicing(m); }}><ReceiptText aria-hidden />{t('billing.invoice')}</Button>
                        )}
                        {!locked && canEdit && open && (
                          <>
                            <Button size="icon" variant="ghost" className="max-sm:size-11" aria-label={t('billing.edit', { name: m.name })} onClick={() => setEditing(m)}><Pencil aria-hidden /></Button>
                            <Button size="icon" variant="ghost" className="max-sm:size-11" aria-label={t('billing.delete', { name: m.name })} onClick={() => setRemoving(m)}><Trash2 aria-hidden /></Button>
                          </>
                        )}
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </ScrollRegion>
      )}
      {!p.canInvoice && open && p.milestones.some((m) => m.status !== 'Invoiced') && <p className="text-xs text-muted-foreground">{t('billing.needsRight')}</p>}

      {editing && <MilestoneDialog project={p} milestone={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
      <ConfirmDialog open={!!invoicing} onOpenChange={(o) => !o && setInvoicing(null)} title={t('billing.confirmTitle', { name: invoicing?.name ?? '' })}
        description={t('billing.confirmDescription', { amount: formatRupiah(invoicing?.amount ?? 0), customer: p.customerName ?? '—',
          ppn: String(n(p.taxPct)), pph: String(n(p.pphPct)) })}
        confirmLabel={t('billing.invoice')} loading={invoice.isPending}
        onConfirm={async () => {
          try {
            await invoice.mutateAsync({ m: invoicing!, date: invoiceDate });
          } catch (err) {
            toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
            throw err;
          }
        }}>
        <Field label={t('billing.invoiceDate')}><DateInput value={invoiceDate} onChange={setInvoiceDate} /></Field>
      </ConfirmDialog>
      <ConfirmDialog open={!!removing} onOpenChange={(o) => !o && setRemoving(null)} tone="danger" title={t('billing.deleteTitle', { name: removing?.name ?? '' })}
        description={t('billing.deleteDescription')} confirmLabel={t('billing.deleteConfirm')} loading={remove.isPending}
        onConfirm={async () => {
          try {
            await remove.mutateAsync(removing!);
          } catch (err) {
            toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
            throw err;
          }
        }} />
    </div>
  );
}

function MilestoneDialog({ project: p, milestone, onClose }: { project: ProjectDetail; milestone: Milestone | null; onClose: () => void }) {
  const { t } = useTranslation('project');
  const queryClient = useQueryClient();
  const [f, setF] = useState({
    name: milestone?.name ?? '',
    plannedDate: milestone?.plannedDate ?? todayIso(),
    amount: milestone ? String(n(milestone.amount)) : '',
    activityId: milestone?.activityId ?? '',
    notes: milestone?.notes ?? '',
  });
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: async () => {
      const body = { name: f.name.trim(), plannedDate: f.plannedDate, amount: toNum(f.amount), activityId: f.activityId || null, notes: f.notes.trim() || null };
      return milestone ? api.put(`${PRJ_BASE}/${p.id}/milestones/${milestone.id}`, body) : api.post(`${PRJ_BASE}/${p.id}/milestones`, body);
    },
    onSuccess: () => {
      toast.success(t('billing.saved'));
      queryClient.invalidateQueries({ queryKey: [PRJ_KEY] });
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const valid = f.name.trim() !== '' && !!f.plannedDate && toNum(f.amount || '0') > 0;
  const pctOfContract = n(p.contractValue) > 0 && toNum(f.amount || '0') > 0 ? (toNum(f.amount) / n(p.contractValue)) * 100 : null;
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{milestone ? t('billing.editTitle') : t('billing.addTitle')}</DialogTitle>
          <DialogDescription>{t('billing.dialogDescription', { number: p.projectNumber })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('billing.milestone')} required>
            <Input value={f.name} maxLength={200} onChange={(e) => setF({ ...f, name: e.target.value })} placeholder={t('billing.namePlaceholder')} />
          </Field>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('billing.plannedDate')} required><DateInput value={f.plannedDate} onChange={(v) => setF({ ...f, plannedDate: v })} /></Field>
            <Field label={t('billing.amountInput')} required
              hint={pctOfContract != null ? t('billing.pctOfContract', { pct: pctOfContract.toFixed(1).replace('.', ',') }) : t('billing.amountHint')}>
              <NumberInput min={0} step="any" className="num" value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} />
            </Field>
          </div>
          <Field label={t('tag.activity')}>
            {(control) => (
              <Select value={f.activityId || NONE} onValueChange={(v) => setF({ ...f, activityId: v === NONE ? '' : v })}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value={NONE}>{t('tag.noActivity')}</SelectItem>
                  {p.activities.map((a) => <SelectItem key={a.id} value={a.id}>{a.code}. {a.name}</SelectItem>)}
                </SelectContent>
              </Select>
            )}
          </Field>
          <Field label={t('form.notes')}><Input value={f.notes} maxLength={500} onChange={(e) => setF({ ...f, notes: e.target.value })} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
