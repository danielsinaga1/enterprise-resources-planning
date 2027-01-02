/** FMEA (RPN & tindakan) dan inspeksi artikel pertama (FAI). */
import { useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatDateTime } from '@/lib/format';
import { cn } from '@/lib/utils';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, DocumentLink, Field, StatusBadge } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { NONE_VALUE, dialogShellClass } from '../sales/dialog-classes-b';
import { useInventoryItemOptions } from '../toll/common';
import {
  DOC_TONE, FAI_REASONS, QI_BASE, errorMessage, evaluate, rpnTone, useDebounced,
  type Fai, type FaiChar, type Fmea, type FmeaRow,
} from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const SCORES = Array.from({ length: 10 }, (_, i) => i + 1);

function useSearchList<T>(path: string, key: string, status: string, search: string) {
  return useQuery({
    queryKey: ['qimprove', key, status, search],
    queryFn: async () => (await api.get<{ data: T[] }>(`${QI_BASE}/${path}`, { params: { status: status || undefined, search: search || undefined } })).data,
    placeholderData: keepPreviousData,
  });
}

function ListFilters({ statuses, ns, status, setStatus, search, setSearch, onCreate, createLabel }: {
  statuses: readonly string[]; ns: string; status: string; setStatus: (v: string) => void; search: string; setSearch: (v: string) => void;
  onCreate?: () => void; createLabel: string;
}) {
  const { t } = useTranslation('qimprove');
  return (
    <div className="flex flex-wrap items-center gap-3">
      <div className="w-full sm:w-44">
        <Select value={status || NONE_VALUE} onValueChange={(v) => setStatus(v === NONE_VALUE ? '' : v)}>
          <SelectTrigger aria-label={t('common.status')}><SelectValue /></SelectTrigger>
          <SelectContent>
            <SelectItem value={NONE_VALUE}>{t('common.allStatuses')}</SelectItem>
            {statuses.map((s) => <SelectItem key={s} value={s}>{t(`${ns}.${s}`)}</SelectItem>)}
          </SelectContent>
        </Select>
      </div>
      <Input type="search" className="w-full sm:w-72" value={search} onChange={(e) => setSearch(e.target.value)} placeholder={t('common.searchPlaceholder')}
        aria-label={t('common.search')} />
      {onCreate && <Button className="sm:ml-auto" onClick={onCreate}><Plus aria-hidden />{createLabel}</Button>}
    </div>
  );
}

// ───────────────────────────── FMEA ─────────────────────────────

export function FmeaTab({ canEdit, openId, onOpen }: { canEdit: boolean; openId: string | null; onOpen: (id: string | null) => void }) {
  const { t } = useTranslation('qimprove');
  const [status, setStatus] = useState('');
  const [searchInput, setSearchInput] = useState('');
  const search = useDebounced(searchInput.trim());
  const query = useSearchList<Fmea>('fmea', 'fmea', status, search);
  const rows = query.data?.data ?? [];
  return (
    <div className="space-y-3">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('fmea.hint')}</p>
      <ListFilters statuses={['Draft', 'Active', 'Archived']} ns="docStatus" status={status} setStatus={setStatus} search={searchInput} setSearch={setSearchInput}
        onCreate={canEdit ? () => onOpen('new') : undefined} createLabel={t('fmea.create')} />
      <ScrollRegion label={t('fmea.tableLabel')} className="relative rounded-md border border-border">
        <table className="w-full min-w-[720px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('fmea.cols.document')}</th>
              <th className={`${th} text-left`}>{t('fmea.cols.scope')}</th>
              <th className={`${th} text-right`}>{t('fmea.cols.maxRpn')}</th>
              <th className={`${th} text-right`}>{t('fmea.cols.high')}</th>
              <th className={`${th} text-right`}>{t('fmea.cols.openActions')}</th>
              <th className={`${th} text-left`}>{t('common.status')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((f) => (
              <tr key={f.id} className="border-t border-border">
                <td className="px-2 py-1.5"><DocumentLink onClick={() => onOpen(f.id)}>{f.fmeaNumber}</DocumentLink><span className="block">{f.title}</span></td>
                <td className="px-2 py-1.5">{t(`fmeaType.${f.fmeaType}`)}<span className="block text-xs text-muted-foreground">
                  {[f.itemName, f.processName].filter(Boolean).join(' · ') || '—'}</span></td>
                <td className="num px-2 py-1.5 text-right">{f.maxRpn ?? '—'}</td>
                <td className={cn('num px-2 py-1.5 text-right', f.highCount > 0 && 'font-medium text-danger-text')}>{f.highCount}</td>
                <td className="num px-2 py-1.5 text-right">{f.openActions}</td>
                <td className="px-2 py-1.5"><StatusBadge status={f.status} label={t(`docStatus.${f.status}`)} tone={DOC_TONE[f.status]} /></td>
              </tr>
            ))}
            {!query.isLoading && rows.length === 0 && <tr><td colSpan={6} className="px-2 py-8 text-center text-muted-foreground">{t('fmea.empty')}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
      {openId && <FmeaDialog key={openId} id={openId === 'new' ? null : openId} canEdit={canEdit} onClose={() => onOpen(null)} onSaved={(id) => onOpen(id)} />}
    </div>
  );
}

const blankRow = (): FmeaRow => ({ step: '', failureMode: '', effect: '', cause: '', controls: '', severity: 5, occurrence: 5, detection: 5, action: '',
  actionOwner: '', actionDue: '', actionTaken: '', newSeverity: null, newOccurrence: null, newDetection: null });

function ScoreSelect({ value, onChange, label, disabled, allowEmpty }: { value: number | null; onChange: (v: number | null) => void; label: string;
  disabled?: boolean; allowEmpty?: boolean }) {
  return (
    <Select value={value == null ? NONE_VALUE : String(value)} onValueChange={(v) => onChange(v === NONE_VALUE ? null : Number(v))} disabled={disabled}>
      <SelectTrigger aria-label={label} className="w-16"><SelectValue /></SelectTrigger>
      <SelectContent>
        {allowEmpty && <SelectItem value={NONE_VALUE}>–</SelectItem>}
        {SCORES.map((s) => <SelectItem key={s} value={String(s)}>{s}</SelectItem>)}
      </SelectContent>
    </Select>
  );
}

function FmeaDialog({ id, canEdit, onClose, onSaved }: { id: string | null; canEdit: boolean; onClose: () => void; onSaved: (id: string) => void }) {
  const { t } = useTranslation('qimprove');
  const queryClient = useQueryClient();
  const { data: items } = useInventoryItemOptions();
  const { data: doc } = useQuery({ queryKey: ['qimprove', 'fmea-detail', id], queryFn: async () => (await api.get<Fmea>(`${QI_BASE}/fmea/${id}`)).data, enabled: !!id });
  const [form, setForm] = useState<{ title: string; fmeaType: string; itemId: string; processName: string; team: string; status: string;
    actionThreshold: string; rows: FmeaRow[] } | null>(null);
  const f = form ?? (id && !doc ? null : {
    title: doc?.title ?? '', fmeaType: doc?.fmeaType ?? 'Process', itemId: doc?.itemId ?? '', processName: doc?.processName ?? '', team: doc?.team ?? '',
    status: doc?.status ?? 'Draft', actionThreshold: String(doc?.actionThreshold ?? 100),
    rows: doc?.rows?.map((r) => ({ ...r, effect: r.effect ?? '', cause: r.cause ?? '', controls: r.controls ?? '', action: r.action ?? '',
      actionOwner: r.actionOwner ?? '', actionDue: r.actionDue ?? '', actionTaken: r.actionTaken ?? '' })) ?? [blankRow()],
  });
  const [error, setError] = useState('');
  const set = (patch: Partial<NonNullable<typeof f>>) => f && setForm({ ...f, ...patch });
  const setRow = (i: number, patch: Partial<FmeaRow>) => f && set({ rows: f.rows.map((r, j) => (j === i ? { ...r, ...patch } : r)) });
  const save = useMutation({
    mutationFn: async () => {
      const body = { ...f, actionThreshold: Number(f!.actionThreshold || 100), itemId: f!.itemId || null };
      return (id ? await api.put<Fmea>(`${QI_BASE}/fmea/${id}`, body) : await api.post<Fmea>(`${QI_BASE}/fmea`, body)).data;
    },
    onSuccess: (d) => {
      toast.success(t('fmea.saved', { number: d.fmeaNumber }));
      queryClient.invalidateQueries({ queryKey: ['qimprove'] });
      setForm(null);
      setError('');
      if (!id) onSaved(d.id);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const threshold = Number(f?.actionThreshold || 100);
  const editable = canEdit;
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{doc ? `${doc.fmeaNumber} · ${doc.title}` : t('fmea.create')}</DialogTitle>
          <DialogDescription>{t('fmea.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {f && (
            <>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <Field label={t('fmea.title')} required className="sm:col-span-2"><Input value={f.title} disabled={!editable} onChange={(e) => set({ title: e.target.value })} /></Field>
                <Field label={t('common.status')}>
                  {(control) => (
                    <Select value={f.status} onValueChange={(v) => set({ status: v })} disabled={!editable}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{(['Draft', 'Active', 'Archived'] as const).map((s) => <SelectItem key={s} value={s}>{t(`docStatus.${s}`)}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
                <Field label={t('fmea.type')}>
                  {(control) => (
                    <Select value={f.fmeaType} onValueChange={(v) => set({ fmeaType: v })} disabled={!editable}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{(['Process', 'Design'] as const).map((s) => <SelectItem key={s} value={s}>{t(`fmeaType.${s}`)}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
                <ComboboxField label={t('fmea.item')} value={f.itemId} disabled={!editable} onChange={(v) => set({ itemId: v })}
                  options={(items ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('fmea.itemPlaceholder')} />
                <Field label={t('fmea.process')}><Input value={f.processName} disabled={!editable} onChange={(e) => set({ processName: e.target.value })} /></Field>
                <Field label={t('fmea.team')} className="sm:col-span-2"><Input value={f.team} disabled={!editable} onChange={(e) => set({ team: e.target.value })} /></Field>
                <Field label={t('fmea.threshold')} hint={t('fmea.thresholdHint')}>
                  <NumberInput min={1} max={1000} step={1} value={f.actionThreshold} disabled={!editable} onChange={(e) => set({ actionThreshold: e.target.value })} />
                </Field>
              </div>
              <ul className="space-y-3" aria-label={t('fmea.rowsLabel')}>
                {f.rows.map((r, i) => {
                  const rpn = r.severity * r.occurrence * r.detection;
                  const newRpn = r.newSeverity && r.newOccurrence && r.newDetection ? r.newSeverity * r.newOccurrence * r.newDetection : null;
                  return (
                    <li key={i} className="space-y-2 rounded-md border border-border p-3">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="text-sm font-medium">{t('fmea.row', { no: i + 1 })}</span>
                        <span className="flex items-center gap-2 text-sm">
                          <span className={cn('rounded px-2 py-0.5', rpnTone(rpn, r.severity, threshold))}>RPN {rpn}</span>
                          {newRpn != null && <span className={cn('rounded px-2 py-0.5', rpnTone(newRpn, r.newSeverity ?? 0, threshold))}>→ {newRpn}</span>}
                          {editable && f.rows.length > 1 && (
                            <Button variant="ghost" size="icon-sm" aria-label={t('fmea.removeRow', { no: i + 1 })}
                              onClick={() => set({ rows: f.rows.filter((_, j) => j !== i) })}><Trash2 aria-hidden /></Button>
                          )}
                        </span>
                      </div>
                      <div className="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-3">
                        {(['step', 'failureMode', 'effect', 'cause', 'controls', 'action', 'actionOwner', 'actionTaken'] as const).map((k) => (
                          <Field key={k} label={t(`fmea.cols.${k}`)} required={k === 'step' || k === 'failureMode'}>
                            <Input value={r[k] ?? ''} disabled={!editable} aria-label={`${t(`fmea.cols.${k}`)} ${i + 1}`} onChange={(e) => setRow(i, { [k]: e.target.value })} />
                          </Field>
                        ))}
                        <Field label={t('fmea.cols.actionDue')}><DateInput value={r.actionDue ?? ''} disabled={!editable} onChange={(v) => setRow(i, { actionDue: v })} /></Field>
                      </div>
                      <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm">
                        <span className="text-muted-foreground">{t('fmea.scores')}</span>
                        {(['severity', 'occurrence', 'detection'] as const).map((k) => (
                          <span key={k} className="flex items-center gap-1">{t(`fmea.short.${k}`)}
                            <ScoreSelect value={r[k]} disabled={!editable} label={`${t(`fmea.cols.${k}`)} ${i + 1}`} onChange={(v) => setRow(i, { [k]: v ?? 1 })} /></span>
                        ))}
                        <span className="text-muted-foreground">{t('fmea.after')}</span>
                        {(['newSeverity', 'newOccurrence', 'newDetection'] as const).map((k) => (
                          <span key={k} className="flex items-center gap-1">{t(`fmea.short.${k}`)}
                            <ScoreSelect value={r[k]} allowEmpty disabled={!editable} label={`${t(`fmea.cols.${k}`)} ${i + 1}`} onChange={(v) => setRow(i, { [k]: v })} /></span>
                        ))}
                      </div>
                      {(rpn >= threshold || r.severity >= 9) && !r.action && <p className="text-xs text-danger-text">{t('fmea.needsAction')}</p>}
                    </li>
                  );
                })}
              </ul>
              {editable && <Button variant="outline" onClick={() => set({ rows: [...f.rows, blankRow()] })}><Plus aria-hidden />{t('fmea.addRow')}</Button>}
            </>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.close')}</Button>
          {editable && f && <Button onClick={() => save.mutate()} disabled={save.isPending || !f.title.trim()}>{t('common.save')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

// ───────────────────────────── FAI ─────────────────────────────

export function FaiTab({ canEdit, openId, onOpen }: { canEdit: boolean; openId: string | null; onOpen: (id: string | null) => void }) {
  const { t } = useTranslation('qimprove');
  const [status, setStatus] = useState('');
  const [searchInput, setSearchInput] = useState('');
  const search = useDebounced(searchInput.trim());
  const query = useSearchList<Fai>('fai', 'fai', status, search);
  const rows = query.data?.data ?? [];
  return (
    <div className="space-y-3">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('fai.hint')}</p>
      <ListFilters statuses={['Draft', 'Approved', 'Rejected']} ns="docStatus" status={status} setStatus={setStatus} search={searchInput} setSearch={setSearchInput}
        onCreate={canEdit ? () => onOpen('new') : undefined} createLabel={t('fai.create')} />
      <ScrollRegion label={t('fai.tableLabel')} className="relative rounded-md border border-border">
        <table className="w-full min-w-[720px] text-sm">
          <thead className="bg-muted/50">
            <tr>
              <th className={`${th} text-left`}>{t('fai.cols.number')}</th>
              <th className={`${th} text-left`}>{t('fai.cols.item')}</th>
              <th className={`${th} text-left`}>{t('fai.cols.reason')}</th>
              <th className={`${th} text-right`}>{t('fai.cols.result')}</th>
              <th className={`${th} text-left`}>{t('common.status')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((a) => (
              <tr key={a.id} className="border-t border-border">
                <td className="px-2 py-1.5"><DocumentLink onClick={() => onOpen(a.id)}>{a.faiNumber}</DocumentLink><span className="block text-xs text-muted-foreground">{formatDate(a.date)}</span></td>
                <td className="px-2 py-1.5">{a.itemName}<span className="block text-xs text-muted-foreground">{a.partyName ?? t('fai.inHouse')}</span></td>
                <td className="px-2 py-1.5">{t(`reason.${a.reason}`)}{a.reference && <span className="block text-xs text-muted-foreground">{a.reference}</span>}</td>
                <td className="num px-2 py-1.5 text-right">{t('fai.passOf', { pass: a.passCount, total: a.charCount })}
                  {a.failCount > 0 && <span className="block text-xs text-danger-text">{t('fai.fails', { count: a.failCount })}</span>}</td>
                <td className="px-2 py-1.5"><StatusBadge status={a.status} label={t(`docStatus.${a.status}`)} tone={DOC_TONE[a.status]} /></td>
              </tr>
            ))}
            {!query.isLoading && rows.length === 0 && <tr><td colSpan={5} className="px-2 py-8 text-center text-muted-foreground">{t('fai.empty')}</td></tr>}
          </tbody>
        </table>
      </ScrollRegion>
      {openId && <FaiDialog key={openId} id={openId === 'new' ? null : openId} canEdit={canEdit} onClose={() => onOpen(null)} onSaved={(id) => onOpen(id)} />}
    </div>
  );
}

const blankChar = (): FaiChar => ({ characteristic: '', specification: '', minValue: '', maxValue: '', unit: '', measuredValue: '', measuredText: '', result: null, notes: '' });

function FaiDialog({ id, canEdit, onClose, onSaved }: { id: string | null; canEdit: boolean; onClose: () => void; onSaved: (id: string) => void }) {
  const { t } = useTranslation('qimprove');
  const queryClient = useQueryClient();
  const key = ['qimprove', 'fai-detail', id];
  const { data: items } = useInventoryItemOptions();
  const { data: doc } = useQuery({ queryKey: key, queryFn: async () => (await api.get<Fai>(`${QI_BASE}/fai/${id}`)).data, enabled: !!id });
  const [form, setForm] = useState<{ date: string; itemId: string; partyId: string; reason: string; reference: string; notes: string; chars: FaiChar[] } | null>(null);
  const f = form ?? (id && !doc ? null : {
    date: doc?.date ?? '', itemId: doc?.itemId ?? '', partyId: doc?.partyId ?? '', reason: doc?.reason ?? 'NewPart', reference: doc?.reference ?? '',
    notes: doc?.notes ?? '', chars: doc?.characteristics?.map((c) => ({ ...c, minValue: c.minValue ?? '', maxValue: c.maxValue ?? '', measuredValue: c.measuredValue ?? '',
      specification: c.specification ?? '', unit: c.unit ?? '', measuredText: c.measuredText ?? '', notes: c.notes ?? '' })) ?? [blankChar()],
  });
  const party = usePartyPicker({ type: 'Supplier', selectedId: f?.partyId || null, activeOnly: true });
  const [decisionNote, setDecisionNote] = useState('');
  const [error, setError] = useState('');
  const draft = !doc || doc.status === 'Draft';
  const editable = canEdit && draft;
  const set = (patch: Partial<NonNullable<typeof f>>) => f && setForm({ ...f, ...patch });
  const setChar = (i: number, patch: Partial<FaiChar>) => f && set({ chars: f.chars.map((c, j) => (j === i ? { ...c, ...patch } : c)) });
  const num = (v: unknown) => (v === '' || v == null ? null : Number(v));
  const done = (d: Fai, message: string) => {
    toast.success(message);
    queryClient.setQueryData(['qimprove', 'fai-detail', d.id], d);
    queryClient.invalidateQueries({ queryKey: ['qimprove'], predicate: (q) => q.queryKey[1] !== 'fai-detail' });
    setForm(null);
    setError('');
  };
  const save = useMutation({
    mutationFn: async () => {
      const body = { ...f, partyId: f!.partyId || null, date: f!.date || null, characteristics: f!.chars.filter((c) => c.characteristic.trim()).map((c) => ({
        ...c, minValue: num(c.minValue), maxValue: num(c.maxValue), measuredValue: num(c.measuredValue) })) };
      return (id ? await api.put<Fai>(`${QI_BASE}/fai/${id}`, body) : await api.post<Fai>(`${QI_BASE}/fai`, body)).data;
    },
    onSuccess: (d) => { done(d, t('fai.saved', { number: d.faiNumber })); if (!id) onSaved(d.id); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const decide = useMutation({
    mutationFn: async (body: { decision?: string; note?: string; reopen?: boolean }) =>
      (body.reopen ? await api.post<Fai>(`${QI_BASE}/fai/${id}/reopen`) : await api.post<Fai>(`${QI_BASE}/fai/${id}/decide`, body)).data,
    onSuccess: (d) => done(d, t(`fai.${d.status}Done`)),
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const busy = save.isPending || decide.isPending;
  const results = f?.chars.map(evaluate) ?? [];
  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">{doc ? <>{doc.faiNumber} · {doc.itemName}
            <StatusBadge status={doc.status} label={t(`docStatus.${doc.status}`)} tone={DOC_TONE[doc.status]} /></> : t('fai.create')}</DialogTitle>
          <DialogDescription>{doc?.decidedAt ? t('fai.decidedBy', { name: doc.decidedByName ?? '—', at: formatDateTime(doc.decidedAt), note: doc.decisionNote ?? '' })
            : t('fai.dialogDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {f && (
            <>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <ComboboxField label={t('fai.cols.item')} required value={f.itemId} disabled={!editable} onChange={(v) => set({ itemId: v })}
                  options={(items ?? []).map((o) => ({ value: o.value, label: o.label }))} placeholder={t('fmea.itemPlaceholder')} />
                <ComboboxField label={t('fai.supplier')} {...party.pickerProps} value={f.partyId} disabled={!editable} onChange={(v) => set({ partyId: v })}
                  placeholder={t('fai.supplierPlaceholder')} />
                <Field label={t('fai.cols.reason')} required>
                  {(control) => (
                    <Select value={f.reason} onValueChange={(v) => set({ reason: v })} disabled={!editable}>
                      <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                      <SelectContent>{FAI_REASONS.map((r) => <SelectItem key={r} value={r}>{t(`reason.${r}`)}</SelectItem>)}</SelectContent>
                    </Select>
                  )}
                </Field>
                <Field label={t('fai.date')}><DateInput value={f.date} disabled={!editable} onChange={(v) => set({ date: v })} /></Field>
                <Field label={t('fai.reference')} hint={t('fai.referenceHint')}><Input value={f.reference} disabled={!editable} onChange={(e) => set({ reference: e.target.value })} /></Field>
                <Field label={t('fai.notes')}><Input value={f.notes} disabled={!editable} onChange={(e) => set({ notes: e.target.value })} /></Field>
              </div>
              <ScrollRegion label={t('fai.charsLabel')} className="relative rounded-md border border-border">
                <table className="w-full min-w-[980px] text-sm">
                  <thead className="bg-muted/50">
                    <tr>
                      {(['characteristic', 'specification', 'min', 'max', 'unit', 'measured', 'result'] as const).map((k) => (
                        <th key={k} className={`${th} text-left`}>{t(`fai.chars.${k}`)}</th>
                      ))}
                      <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
                    </tr>
                  </thead>
                  <tbody>
                    {f.chars.map((c, i) => {
                      const res = results[i];
                      const auto = c.measuredValue !== '' && c.measuredValue != null && (c.minValue !== '' || c.maxValue !== '');
                      return (
                        <tr key={i} className="border-t border-border">
                          <td className="px-1 py-1"><Input aria-label={`${t('fai.chars.characteristic')} ${i + 1}`} value={c.characteristic} disabled={!editable}
                            onChange={(e) => setChar(i, { characteristic: e.target.value })} /></td>
                          <td className="px-1 py-1"><Input aria-label={`${t('fai.chars.specification')} ${i + 1}`} value={c.specification ?? ''} disabled={!editable}
                            onChange={(e) => setChar(i, { specification: e.target.value })} /></td>
                          <td className="w-24 px-1 py-1"><NumberInput aria-label={`${t('fai.chars.min')} ${i + 1}`} step="any" value={String(c.minValue ?? '')} disabled={!editable}
                            onChange={(e) => setChar(i, { minValue: e.target.value })} /></td>
                          <td className="w-24 px-1 py-1"><NumberInput aria-label={`${t('fai.chars.max')} ${i + 1}`} step="any" value={String(c.maxValue ?? '')} disabled={!editable}
                            onChange={(e) => setChar(i, { maxValue: e.target.value })} /></td>
                          <td className="w-20 px-1 py-1"><Input aria-label={`${t('fai.chars.unit')} ${i + 1}`} value={c.unit ?? ''} disabled={!editable}
                            onChange={(e) => setChar(i, { unit: e.target.value })} /></td>
                          <td className="w-28 px-1 py-1"><NumberInput aria-label={`${t('fai.chars.measured')} ${i + 1}`} step="any" value={String(c.measuredValue ?? '')} disabled={!editable}
                            onChange={(e) => setChar(i, { measuredValue: e.target.value })} /></td>
                          <td className="w-32 px-1 py-1">
                            {auto ? (
                              <span className={cn('rounded px-2 py-1 text-xs', res === 'Pass' ? 'bg-success-subtle text-success-text' : 'bg-danger-subtle text-danger-text')}>{t(`fai.result.${res}`)}</span>
                            ) : (
                              <Select value={c.result ?? NONE_VALUE} onValueChange={(v) => setChar(i, { result: v === NONE_VALUE ? null : (v as 'Pass' | 'Fail') })} disabled={!editable}>
                                <SelectTrigger aria-label={`${t('fai.chars.result')} ${i + 1}`}><SelectValue /></SelectTrigger>
                                <SelectContent>
                                  <SelectItem value={NONE_VALUE}>{t('fai.result.none')}</SelectItem>
                                  <SelectItem value="Pass">{t('fai.result.Pass')}</SelectItem>
                                  <SelectItem value="Fail">{t('fai.result.Fail')}</SelectItem>
                                </SelectContent>
                              </Select>
                            )}
                          </td>
                          <td className="px-1 py-1 text-right">
                            {editable && f.chars.length > 1 && <Button variant="ghost" size="icon-sm" aria-label={t('fai.removeChar', { no: i + 1 })}
                              onClick={() => set({ chars: f.chars.filter((_, j) => j !== i) })}><Trash2 aria-hidden /></Button>}
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </ScrollRegion>
              {editable && <Button variant="outline" onClick={() => set({ chars: [...f.chars, blankChar()] })}><Plus aria-hidden />{t('fai.addChar')}</Button>}
              <p className="text-sm text-muted-foreground">{t('fai.tally', { pass: results.filter((r) => r === 'Pass').length, fail: results.filter((r) => r === 'Fail').length,
                pending: results.filter((r) => r == null).length })}</p>
              {canEdit && doc && draft && !form && (
                <Field label={t('fai.decisionNote')} hint={t('fai.decisionHint')}><Input value={decisionNote} onChange={(e) => setDecisionNote(e.target.value)} /></Field>
              )}
            </>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={busy}>{t('common.close')}</Button>
          {editable && f && (form || !doc) && <Button onClick={() => save.mutate()} disabled={busy || !f.itemId}>{t('common.save')}</Button>}
          {canEdit && doc && draft && !form && (
            <>
              <Button variant="outline" className="text-danger-text" disabled={busy} onClick={() => decide.mutate({ decision: 'Rejected', note: decisionNote })}>{t('fai.reject')}</Button>
              <Button disabled={busy} onClick={() => decide.mutate({ decision: 'Approved', note: decisionNote })}>{t('fai.approve')}</Button>
            </>
          )}
          {canEdit && doc && !draft && <Button variant="outline" disabled={busy} onClick={() => decide.mutate({ reopen: true })}>{t('fai.reopen')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
