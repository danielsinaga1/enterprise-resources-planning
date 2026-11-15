/**
 * Catat / ubah dokumen pabean: jenis BC, nomor & tanggal pendaftaran, nomor aju, mitra, valuta & nilai pabean, dan
 * dokumen barang yang ditautkan (STT untuk pemasukan, surat jalan untuk pengeluaran, atau gerakan stok manual).
 */
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { X } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { usePartyPicker } from '@/hooks/usePartyPicker';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import {
  KB_BASE,
  errorMessage,
  num,
  qty,
  todayIso,
  useDocTypes,
  type Candidate,
  type Direction,
  type KbDocumentDetail,
  type SourceType,
} from './common';

interface Picked {
  sourceType: SourceType;
  sourceId: string;
  number: string;
}

const key = (p: { sourceType: string; sourceId: string }) => `${p.sourceType}:${p.sourceId}`;

export default function DocumentDialog({ direction, doc, preselect, onClose, onSaved }: {
  direction: Direction;
  doc?: KbDocumentDetail | null;
  preselect?: Picked | null;
  onClose: () => void;
  onSaved?: (doc: KbDocumentDetail) => void;
}) {
  const { t } = useTranslation('bonded');
  const queryClient = useQueryClient();
  const { data: types } = useDocTypes(false);
  const [f, setF] = useState(() => ({
    docTypeId: doc?.docTypeId ?? '',
    ajuNumber: doc?.ajuNumber ?? '',
    registrationNumber: doc?.registrationNumber ?? '',
    registrationDate: doc?.registrationDate ?? todayIso(),
    partyId: doc?.partyId ?? '',
    partyName: doc?.partyNameText ?? '',
    countryCode: doc?.countryCode ?? '',
    currency: doc?.currency ?? 'IDR',
    exchangeRate: doc && num(doc.exchangeRate) !== 1 ? String(num(doc.exchangeRate)) : '',
    customsValue: doc?.customsValue != null ? String(num(doc.customsValue)) : '',
    notes: doc?.notes ?? '',
  }));
  const [picked, setPicked] = useState<Map<string, Picked>>(() => {
    const m = new Map<string, Picked>();
    (doc?.sources ?? []).forEach((s) => m.set(key(s), { sourceType: s.sourceType, sourceId: s.sourceId, number: s.sourceNumber }));
    if (preselect) m.set(key(preselect), preselect);
    return m;
  });
  const [search, setSearch] = useState('');
  const [kbOnly, setKbOnly] = useState(true);
  const [error, setError] = useState('');
  const set = <K extends keyof typeof f>(k: K, v: (typeof f)[K]) => setF((prev) => ({ ...prev, [k]: v }));

  const typeOptions = useMemo(
    () => (types ?? []).filter((x) => x.direction === direction && (x.isActive || x.id === doc?.docTypeId)),
    [types, direction, doc?.docTypeId],
  );
  const candidates = useQuery({
    queryKey: ['bonded', 'candidates', direction, search, kbOnly],
    queryFn: async () =>
      (await api.get<Candidate[]>(`${KB_BASE}/documents/candidates`, {
        params: { direction, search: search || undefined, kbOnly },
      })).data,
  });
  const partyPicker = usePartyPicker({ selectedId: f.partyId || null, activeOnly: true });

  const toggle = (c: Picked, on: boolean) =>
    setPicked((prev) => {
      const next = new Map(prev);
      if (on) next.set(key(c), c);
      else next.delete(key(c));
      return next;
    });

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        direction,
        docTypeId: f.docTypeId,
        ajuNumber: f.ajuNumber || null,
        registrationNumber: f.registrationNumber,
        registrationDate: f.registrationDate,
        partyId: f.partyId || null,
        partyName: f.partyName || null,
        countryCode: f.countryCode || null,
        currency: f.currency || 'IDR',
        exchangeRate: f.exchangeRate ? Number(f.exchangeRate) : null,
        customsValue: f.customsValue ? Number(f.customsValue) : null,
        notes: f.notes || null,
        sources: [...picked.values()].map((p) => ({ sourceType: p.sourceType, sourceId: p.sourceId })),
      };
      return doc
        ? (await api.put<KbDocumentDetail>(`${KB_BASE}/documents/${doc.id}`, body)).data
        : (await api.post<KbDocumentDetail>(`${KB_BASE}/documents`, body)).data;
    },
    onSuccess: (d) => {
      toast.success(t('documents.saved'));
      queryClient.invalidateQueries({ queryKey: ['bonded'] });
      onSaved?.(d);
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });

  const foreign = f.currency.toUpperCase() !== 'IDR';
  const valid = !!f.docTypeId && !!f.registrationNumber.trim() && !!f.registrationDate && picked.size > 0
    && (!foreign || !f.customsValue || Number(f.exchangeRate) > 0);
  const list = (candidates.data ?? []).filter((c) => !picked.has(key(c)));

  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{doc ? t('documents.form.titleEdit', { number: doc.registrationNumber }) : t(`documents.form.titleCreate.${direction}`)}</DialogTitle>
          <DialogDescription>{t(`documents.form.description.${direction}`)}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t('documents.form.type')} required className="sm:col-span-2">
              {(control) => (
                <Select value={f.docTypeId} onValueChange={(v) => set('docTypeId', v ?? '')}>
                  <SelectTrigger {...control}><SelectValue placeholder={t('documents.form.typePlaceholder')} /></SelectTrigger>
                  <SelectContent>{typeOptions.map((x) => <SelectItem key={x.id} value={x.id}>{x.code} · {x.name}</SelectItem>)}</SelectContent>
                </Select>
              )}
            </Field>
            <Field label={t('documents.form.registrationNumber')} required><Input value={f.registrationNumber} onChange={(e) => set('registrationNumber', e.target.value)} /></Field>
            <Field label={t('documents.form.registrationDate')} required><DateInput value={f.registrationDate} onChange={(v) => set('registrationDate', v)} /></Field>
            <Field label={t('documents.form.ajuNumber')} hint={t('documents.form.ajuHint')} className="sm:col-span-2"><Input value={f.ajuNumber} onChange={(e) => set('ajuNumber', e.target.value)} /></Field>
            <div className="sm:col-span-2">
              <ComboboxField label={t(`documents.form.party.${direction}`)} {...partyPicker.pickerProps} value={f.partyId}
                onChange={(v) => set('partyId', v)} placeholder={t('documents.form.partyPlaceholder')} hint={t('documents.form.partyHint')} />
            </div>
            {!f.partyId && (
              <Field label={t('documents.form.partyName')} hint={t('documents.form.partyNameHint')} className="sm:col-span-2">
                <Input value={f.partyName} onChange={(e) => set('partyName', e.target.value)} />
              </Field>
            )}
            <Field label={t(`documents.form.country.${direction}`)} hint={t('documents.form.countryHint')}>
              <Input maxLength={2} value={f.countryCode} onChange={(e) => set('countryCode', e.target.value.toUpperCase())} />
            </Field>
            <Field label={t('documents.form.currency')}><Input maxLength={3} value={f.currency} onChange={(e) => set('currency', e.target.value.toUpperCase())} /></Field>
            <Field label={t(`documents.form.value.${direction}`)} hint={t('documents.form.valueHint')}>
              <NumberInput min={0} step="any" value={f.customsValue} onChange={(e) => set('customsValue', e.target.value)} />
            </Field>
            {foreign && (
              <Field label={t('documents.form.rate')} hint={t('documents.form.rateHint')} required={!!f.customsValue}>
                <NumberInput min={0} step="any" value={f.exchangeRate} onChange={(e) => set('exchangeRate', e.target.value)} />
              </Field>
            )}
            <Field label={t('common.notes')} className="sm:col-span-2"><Input value={f.notes} onChange={(e) => set('notes', e.target.value)} /></Field>
          </div>

          <div className="space-y-2">
            <p className="text-sm font-medium">{t(`documents.form.sources.${direction}`)}</p>
            {picked.size > 0 ? (
              <div className="flex flex-wrap gap-1.5">
                {[...picked.values()].map((p) => (
                  <span key={key(p)} className="inline-flex items-center gap-1 rounded-sm bg-primary-subtle px-2 py-0.5 text-xs text-primary-subtle-foreground">
                    {t(`sourceTypes.${p.sourceType}`)} {p.number}
                    <button type="button" aria-label={t('documents.form.unlink', { number: p.number })} onClick={() => toggle(p, false)}>
                      <X className="size-3" aria-hidden />
                    </button>
                  </span>
                ))}
              </div>
            ) : (
              <p className="text-xs text-warning-text">{t('documents.form.noSources')}</p>
            )}
            <div className="flex flex-wrap items-center gap-3">
              <Input className="w-64" placeholder={t('documents.form.searchSources')} value={search} onChange={(e) => setSearch(e.target.value)}
                aria-label={t('documents.form.searchSources')} />
              <label className="flex items-center gap-2 text-sm">
                <Switch checked={kbOnly} onCheckedChange={(v: boolean) => setKbOnly(v)} />
                {t('documents.form.kbOnly')}
              </label>
            </div>
            <div className="max-h-64 overflow-auto rounded-md border border-border">
              <table className="w-full text-sm">
                <thead className="sticky top-0 bg-muted/80 text-xs text-muted-foreground">
                  <tr>
                    <th className="w-9 px-2 py-1.5" />
                    <th className="px-2 py-1.5 text-left">{t('documents.form.cols.document')}</th>
                    <th className="px-2 py-1.5 text-left">{t('common.date')}</th>
                    <th className="px-2 py-1.5 text-left">{t('documents.form.cols.items')}</th>
                    <th className="px-2 py-1.5 text-right">{t('documents.form.cols.qty')}</th>
                  </tr>
                </thead>
                <tbody>
                  {list.map((c) => (
                    <tr key={key(c)} className="border-t border-border">
                      <td className="px-2 py-1.5">
                        <Checkbox aria-label={c.number} checked={false}
                          onCheckedChange={(on: boolean) => toggle({ sourceType: c.sourceType, sourceId: c.sourceId, number: c.number }, on)} />
                      </td>
                      <td className="px-2 py-1.5">
                        <span className="font-medium">{c.number}</span>
                        <span className="block text-xs text-muted-foreground">{t(`sourceTypes.${c.sourceType}`)}{c.partyName ? ` · ${c.partyName}` : ''}</span>
                      </td>
                      <td className="num px-2 py-1.5 whitespace-nowrap">{formatDate(c.date)}</td>
                      <td className="max-w-56 truncate px-2 py-1.5 text-xs" title={c.items ?? ''}>{c.items}</td>
                      <td className="num px-2 py-1.5 text-right">{qty(c.totalQty)}</td>
                    </tr>
                  ))}
                  {!candidates.isLoading && list.length === 0 && (
                    <tr><td colSpan={5} className="px-2 py-4 text-center text-muted-foreground">{t('documents.form.noCandidates')}</td></tr>
                  )}
                </tbody>
              </table>
            </div>
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>{save.isPending ? t('common.saving') : t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
