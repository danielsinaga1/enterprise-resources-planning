/**
 * Form kontrak: buat/ubah Draft (jenis, pemasok, masa berlaku, plafon/pajak/retensi, baris) dan adendum kontrak aktif
 * (baris, harga, tanggal berakhir, plafon — dengan alasan). Batas adendum (komitmen ≥ dipesan, BOQ ≥ disertifikasi, tarif
 * baris tersertifikasi tetap) ditampilkan per baris dan diperiksa ulang server.
 */
import { useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatNumber, formatRupiah } from '@/lib/format';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Textarea } from '@/components/ui/textarea';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '@/components/overlays/ComboboxField';
import { OptionPicker } from '@/components/purchase-cash/OptionPicker';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { useInventoryItemOptions } from '@/components/toll/common';
import { useProjectOptions } from '@/components/project/common';
import {
  KTR_BASE,
  KTR_KEY,
  accountOptions,
  errorMessage,
  n,
  todayIso,
  useLeafAccounts,
  type ContractDetail,
  type ContractKind,
} from './common';

const NONE = '__none__';

interface LineForm {
  key: string;
  id?: string;
  inventoryItemId: string;
  description: string;
  unit: string;
  quantity: string;
  rate: string;
  notes: string;
  /** Kuantitas yang sudah dipakai (dipesan/disertifikasi) — batas bawah adendum. */
  used: number;
}

const key = () => crypto.randomUUID();
const str = (v: unknown) => (v == null ? '' : String(Number(v)));
const toNum = (v: string) => Number(v.replace(',', '.'));
const blankLine = (): LineForm => ({ key: key(), inventoryItemId: '', description: '', unit: '', quantity: '', rate: '', notes: '', used: 0 });

function addDays(iso: string, days: number): string {
  const d = new Date(`${iso}T00:00:00`);
  d.setDate(d.getDate() + days);
  const pad = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

export default function ContractFormDialog({ mode, contract, initialKind = 'Supply', onClose, onSaved }: {
  mode: 'create' | 'edit' | 'amend';
  contract: ContractDetail | null;
  initialKind?: ContractKind;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const { t } = useTranslation('contract');
  const queryClient = useQueryClient();
  const amend = mode === 'amend' && !!contract;
  const { data: items } = useInventoryItemOptions();
  const { data: accounts } = useLeafAccounts();
  const { data: projectOptions } = useProjectOptions(mode !== 'amend');
  const start = todayIso();
  const [f, setF] = useState({
    kind: (contract?.kind ?? initialKind) as ContractKind,
    partyId: contract?.partyId ?? '',
    title: contract?.title ?? '',
    referenceNo: contract?.referenceNo ?? '',
    startDate: contract?.startDate ?? start,
    endDate: contract?.endDate ?? addDays(start, 364),
    valueCap: str(contract?.valueCap),
    paymentTermDays: contract?.paymentTermDays != null ? String(contract.paymentTermDays) : '30',
    taxPct: contract ? str(contract.taxPct) : '11',
    pphPct: contract ? str(contract.pphPct) : '',
    retentionPct: contract ? str(contract.retentionPct) : '5',
    expenseAccountId: contract?.expenseAccountId ?? '',
    retentionAccountId: contract?.retentionAccountId ?? '',
    notes: contract?.notes ?? '',
    reason: '',
    projectId: contract?.projectId ?? '',
    projectActivityId: contract?.projectActivityId ?? '',
  });
  const [lines, setLines] = useState<LineForm[]>(contract && contract.lines.length > 0
    ? contract.lines.map((l) => ({
      key: key(), id: amend ? l.id : undefined, inventoryItemId: l.inventoryItemId ?? '', description: l.description, unit: l.unit,
      quantity: str(l.quantity), rate: str(l.rate), notes: l.notes ?? '',
      used: n(contract.kind === 'Work' ? l.certifiedQty : l.orderedQty),
    }))
    : [blankLine()]);
  const [error, setError] = useState('');
  const set = (patch: Partial<typeof f>) => setF((prev) => ({ ...prev, ...patch }));
  const setLine = (k: string, patch: Partial<LineForm>) => setLines((prev) => prev.map((l) => (l.key === k ? { ...l, ...patch } : l)));
  const partyPicker = usePartyPicker({ type: 'Supplier', selectedId: f.partyId || null, known: contract ? { id: contract.partyId, name: contract.partyName } : null });
  const work = f.kind === 'Work';
  const itemOptions = useMemo(() => (items ?? []).map((i) => ({ value: i.value, label: i.label })), [items]);

  const filled = lines.filter((l) => l.description.trim() || l.inventoryItemId || l.rate || l.quantity);
  const lineValue = (l: LineForm) => (l.quantity && l.rate ? toNum(l.quantity) * toNum(l.rate) : 0);
  const total = filled.reduce((s, l) => s + lineValue(l), 0);
  const openQty = filled.some((l) => !l.quantity);

  const save = useMutation({
    mutationFn: async () => {
      const lineBody = filled.map((l) => ({
        ...(l.id ? { id: l.id } : {}),
        inventoryItemId: work ? null : l.inventoryItemId || null,
        description: l.description.trim() || null,
        unit: l.unit.trim(),
        quantity: l.quantity.trim() === '' ? null : toNum(l.quantity),
        rate: l.rate.trim() === '' ? null : toNum(l.rate),
        notes: l.notes.trim() || null,
      }));
      if (amend) {
        const body: Record<string, unknown> = { reason: f.reason.trim(), endDate: f.endDate, lines: lineBody };
        if (!work) body.valueCap = f.valueCap.trim() === '' ? null : toNum(f.valueCap);
        return (await api.post<ContractDetail>(`${KTR_BASE}/${contract!.id}/amend`, body)).data;
      }
      const body = {
        kind: f.kind,
        partyId: f.partyId || null,
        title: f.title.trim(),
        referenceNo: f.referenceNo.trim() || null,
        startDate: f.startDate,
        endDate: f.endDate,
        valueCap: work || f.valueCap.trim() === '' ? null : toNum(f.valueCap),
        paymentTermDays: f.paymentTermDays.trim() === '' ? null : toNum(f.paymentTermDays),
        taxPct: f.taxPct.trim() === '' ? 0 : toNum(f.taxPct),
        pphPct: work && f.pphPct.trim() !== '' ? toNum(f.pphPct) : 0,
        retentionPct: work && f.retentionPct.trim() !== '' ? toNum(f.retentionPct) : 0,
        expenseAccountId: work ? f.expenseAccountId || null : null,
        retentionAccountId: work ? f.retentionAccountId || null : null,
        projectId: f.projectId || null,
        projectActivityId: f.projectId ? f.projectActivityId || null : null,
        notes: f.notes.trim() || null,
        lines: lineBody,
      };
      return (mode === 'edit' && contract
        ? await api.put<ContractDetail>(`${KTR_BASE}/${contract.id}`, body)
        : await api.post<ContractDetail>(KTR_BASE, body)).data;
    },
    onSuccess: (d) => {
      toast.success(amend ? t('form.amended', { number: d.contractNumber }) : mode === 'edit' ? t('form.updated') : t('form.created', { number: d.contractNumber }));
      queryClient.invalidateQueries({ queryKey: [KTR_KEY] });
      onSaved(d.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const linesValid = filled.length > 0 && filled.every((l) => (l.description.trim() || l.inventoryItemId) && l.unit.trim() && l.rate.trim() !== ''
    && toNum(l.rate) >= 0 && (!work || (l.quantity.trim() !== '' && toNum(l.quantity) > 0)));
  const valid = amend
    ? f.reason.trim().length > 0 && !!f.endDate && linesValid
    : !!f.partyId && f.title.trim() !== '' && !!f.startDate && !!f.endDate && f.endDate >= f.startDate && linesValid;

  const title = amend ? t('form.amendTitle', { number: contract!.contractNumber })
    : mode === 'edit' ? t('form.editTitle', { number: contract?.contractNumber }) : t(`form.createTitle.${f.kind}`);

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>{amend ? t('form.amendDescription') : t(`kindHint.${f.kind}`)}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4 [&>*]:min-w-0">
          {amend ? (
            <dl className="grid grid-cols-1 gap-x-4 gap-y-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-3">
              <div><dt className="text-xs text-muted-foreground">{t('detail.supplier')}</dt><dd>{contract!.partyName}</dd></div>
              <div className="sm:col-span-2"><dt className="text-xs text-muted-foreground">{t('form.title')}</dt><dd>{contract!.title}</dd></div>
              <div><dt className="text-xs text-muted-foreground">{t('form.startDate')}</dt><dd>{formatDate(contract!.startDate)}</dd></div>
              <div className="sm:col-span-2"><dt className="text-xs text-muted-foreground">{t('detail.value')}</dt>
                <dd className="num">{contract!.contractValue == null ? t('list.noCap') : formatRupiah(contract!.contractValue)}</dd></div>
            </dl>
          ) : (
            <>
              {mode === 'create' && (
                <fieldset className="min-w-0">
                  <legend className="mb-1.5 text-sm font-medium">{t('form.kind')}</legend>
                  <div role="radiogroup" aria-label={t('form.kind')} className="grid gap-2 sm:grid-cols-2">
                    {(['Supply', 'Work'] as const).map((k) => (
                      <label key={k} className={cn('flex cursor-pointer flex-col gap-1 rounded-md border p-3 text-sm', f.kind === k ? 'border-primary bg-primary-subtle/40' : 'border-border')}>
                        <span className="flex items-center gap-2 font-medium">
                          <input type="radio" name="ktr-kind" value={k} checked={f.kind === k} onChange={() => set({ kind: k })} className="accent-primary" />
                          {t(`kind.${k}`)}
                        </span>
                        <span className="text-xs text-muted-foreground">{t(`kindHint.${k}`)}</span>
                      </label>
                    ))}
                  </div>
                </fieldset>
              )}
              <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
                <Field label={t('detail.supplier')} required>
                  <OptionPicker {...partyPicker.pickerProps} value={f.partyId} onChange={(v: string) => set({ partyId: v })} placeholder={t('form.supplierPlaceholder')} />
                </Field>
                <Field label={t('form.referenceNo')} hint={t('form.referenceNoHint')}>
                  <Input value={f.referenceNo} maxLength={100} onChange={(e) => set({ referenceNo: e.target.value })} />
                </Field>
              </div>
              <Field label={t('form.title')} required>
                <Input value={f.title} maxLength={200} onChange={(e) => set({ title: e.target.value })} placeholder={t(`form.titlePlaceholder.${f.kind}`)} />
              </Field>
            </>
          )}

          <div className="grid min-w-0 grid-cols-2 gap-3 sm:grid-cols-4">
            {!amend && <Field label={t('form.startDate')} required><DateInput value={f.startDate} onChange={(v) => set({ startDate: v })} /></Field>}
            <Field label={t('form.endDate')} required><DateInput value={f.endDate} onChange={(v) => set({ endDate: v })} /></Field>
            {!work && (
              <Field label={t('form.valueCap')} hint={t('form.valueCapHint')} className={amend ? 'sm:col-span-2' : undefined}>
                <NumberInput min={0} step="any" value={f.valueCap} onChange={(e) => set({ valueCap: e.target.value })} placeholder={t('form.valueCapPlaceholder')} />
              </Field>
            )}
            {!amend && (
              <Field label={t('form.paymentTerm')}>
                <NumberInput min={0} max={365} step={1} value={f.paymentTermDays} onChange={(e) => set({ paymentTermDays: e.target.value })} />
              </Field>
            )}
          </div>

          {!amend && (
            <div className="grid min-w-0 grid-cols-2 gap-3 sm:grid-cols-4">
              <Field label={t('form.taxPct')}><NumberInput min={0} max={100} step="any" value={f.taxPct} onChange={(e) => set({ taxPct: e.target.value })} /></Field>
              {work && (
                <>
                  <Field label={t('form.pphPct')}><NumberInput min={0} max={100} step="any" value={f.pphPct} onChange={(e) => set({ pphPct: e.target.value })} placeholder="0" /></Field>
                  <Field label={t('form.retentionPct')} hint={t('form.retentionPctHint')}>
                    <NumberInput min={0} max={50} step="any" value={f.retentionPct} onChange={(e) => set({ retentionPct: e.target.value })} />
                  </Field>
                </>
              )}
            </div>
          )}
          {!amend && (projectOptions ?? []).length > 0 && (
            <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
              <ComboboxField label={t('form.project')} value={f.projectId || NONE} hint={t(work ? 'form.projectHintWork' : 'form.projectHint')}
                options={[{ value: NONE, label: t('form.noProject') }, ...(projectOptions ?? []).map((o) => ({ value: o.id, label: `${o.projectNumber} · ${o.name}` }))]}
                onChange={(v) => set({ projectId: v === NONE ? '' : v, projectActivityId: '' })} placeholder={t('form.noProject')} />
              {f.projectId && (
                <ComboboxField label={t('form.projectActivity')} value={f.projectActivityId || NONE}
                  options={[{ value: NONE, label: t('form.noProjectActivity') },
                    ...((projectOptions ?? []).find((o) => o.id === f.projectId)?.activities ?? []).map((a) => ({ value: a.id, label: `${a.code}. ${a.name}` }))]}
                  onChange={(v) => set({ projectActivityId: v === NONE ? '' : v })} placeholder={t('form.noProjectActivity')} />
              )}
            </div>
          )}
          {!amend && work && (
            <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
              <ComboboxField label={t('form.expenseAccount')} value={f.expenseAccountId} options={accountOptions(accounts, ['EXPENSE', 'ASSET'])}
                onChange={(v) => set({ expenseAccountId: v })} placeholder={t('form.accountPlaceholder')} hint={t('form.expenseAccountHint')} />
              <ComboboxField label={t('form.retentionAccount')} value={f.retentionAccountId || NONE}
                options={[{ value: NONE, label: t('form.defaultRetentionAccount') }, ...accountOptions(accounts, ['LIABILITY'])]}
                onChange={(v) => set({ retentionAccountId: v === NONE ? '' : v })} placeholder={t('form.defaultRetentionAccount')} hint={t('form.retentionAccountHint')} />
            </div>
          )}

          <section className="min-w-0 space-y-2" aria-labelledby="ktr-form-lines">
            <div>
              <h3 id="ktr-form-lines" className="text-sm font-medium">{t(work ? 'form.boqLines' : 'form.supplyLines')}</h3>
              <p className="text-xs text-muted-foreground">{t(work ? 'form.boqHint' : 'form.supplyHint')}</p>
            </div>
            {lines.map((l, idx) => {
              const no = idx + 1;
              const minQty = l.used > 0 ? l.used : 0;
              const rateLocked = amend && work && l.used > 0;
              return (
                <div key={l.key} className="min-w-0 space-y-2 rounded-md border border-border p-3">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-xs font-medium text-muted-foreground">{t('form.lineNo', { n: no })}</span>
                    <Button variant="ghost" size="icon" className="max-sm:size-11" disabled={lines.length === 1 || l.used > 0}
                      title={l.used > 0 ? t(work ? 'form.lineUsedWork' : 'form.lineUsedSupply') : undefined}
                      aria-label={t('form.removeLine', { n: no })} onClick={() => setLines((prev) => prev.filter((x) => x.key !== l.key))}>
                      <Trash2 aria-hidden />
                    </Button>
                  </div>
                  <div className={cn('grid min-w-0 grid-cols-1 gap-2', work ? 'sm:grid-cols-[minmax(0,1fr)]' : 'sm:grid-cols-2')}>
                    {!work && (
                      <Field label={t('form.item', { n: no })}>
                        {(control) => (
                          <OptionPicker {...control} options={itemOptions} value={l.inventoryItemId} emptyLabel={t('form.noItem')}
                            disabled={amend && l.used > 0 && !!l.id}
                            onChange={(v: string) => {
                              const it = (items ?? []).find((x) => x.value === v);
                              setLine(l.key, { inventoryItemId: v, description: l.description || it?.name || '', unit: it?.unit ?? l.unit });
                            }} placeholder={t('form.itemPlaceholder')} />
                        )}
                      </Field>
                    )}
                    <Field label={t('form.description', { n: no })} required={work || !l.inventoryItemId}>
                      <Input value={l.description} maxLength={300} onChange={(e) => setLine(l.key, { description: e.target.value })}
                        placeholder={t(work ? 'form.descriptionPlaceholderWork' : 'form.descriptionPlaceholder')} />
                    </Field>
                  </div>
                  <div className="grid min-w-0 grid-cols-2 gap-2 sm:grid-cols-4">
                    <Field label={t('form.unit', { n: no })} required>
                      <Input value={l.unit} maxLength={30} disabled={amend && l.used > 0} onChange={(e) => setLine(l.key, { unit: e.target.value })}
                        placeholder={work ? 'm3' : 'kg'} />
                    </Field>
                    <Field label={t(work ? 'form.boqQty' : 'form.committedQty', { n: no })} required={work}
                      hint={l.used > 0 ? t(work ? 'form.certifiedHint' : 'form.orderedHint', { qty: formatNumber(l.used, { maxDecimals: 3 }), unit: l.unit })
                        : !work ? t('form.openQtyHint') : undefined}>
                      <NumberInput min={minQty} step="any" value={l.quantity} onChange={(e) => setLine(l.key, { quantity: e.target.value })} />
                    </Field>
                    <Field label={t(work ? 'form.rate' : 'form.price', { n: no })} required hint={rateLocked ? t('form.rateLocked') : undefined}>
                      <NumberInput min={0} step="any" value={l.rate} disabled={rateLocked} onChange={(e) => setLine(l.key, { rate: e.target.value })} />
                    </Field>
                    <div className="flex flex-col justify-end text-right">
                      <span className="text-xs text-muted-foreground">{t('form.lineValue')}</span>
                      <span className="num text-sm font-medium">{l.quantity && l.rate ? formatRupiah(lineValue(l)) : '—'}</span>
                    </div>
                  </div>
                </div>
              );
            })}
            <div className="flex flex-wrap items-center justify-between gap-2">
              <Button variant="outline" size="sm" onClick={() => setLines((prev) => [...prev, blankLine()])}><Plus aria-hidden />{t('form.addLine')}</Button>
              <p className="text-sm">
                <span className="text-muted-foreground">{t(work ? 'form.boqTotal' : 'form.committedTotal')} </span>
                <span className="num font-semibold">{formatRupiah(total)}</span>
                {!work && openQty && <span className="block text-xs text-muted-foreground">{t('form.openQtyNote')}</span>}
              </p>
            </div>
          </section>

          {amend ? (
            <Field label={t('form.reason')} required hint={t('form.reasonHint')}>
              <Textarea rows={2} value={f.reason} maxLength={500} onChange={(e) => set({ reason: e.target.value })} />
            </Field>
          ) : (
            <Field label={t('form.notes')}>
              <Textarea rows={2} value={f.notes} maxLength={2000} onChange={(e) => set({ notes: e.target.value })} />
            </Field>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); save.mutate(); }} disabled={!valid || save.isPending}>
            {save.isPending ? t('common.saving') : amend ? t('form.saveAmendment') : mode === 'edit' ? t('common.save') : t('form.createDraft')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
