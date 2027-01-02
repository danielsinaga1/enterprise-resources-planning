/**
 * Lembar hitung: hitung buta (stok sistem disembunyikan sampai disubmit), simpan bertahap, cetak lembar kosong,
 * submit → Stok Opname penyesuaian; setelah submit tampil stok sistem, selisih, dan akurasi per baris.
 */
import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Printer } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate, formatRupiah } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { labelPayload } from '../barcode/common';
import { qrSvg } from '../barcode/labels';
import { CC_BASE, CLASS_TONE, COUNT_TONE, errorMessage, num, qty, previousCount, type CountDetail, type PreviousCount } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c] as string));
}

/** Lembar hitung kosong untuk dibawa ke gudang (tanpa stok sistem). */
async function printSheet(c: CountDetail, t: (k: string, o?: Record<string, unknown>) => string) {
  const qr = await qrSvg(labelPayload.count(c.id));
  const rows = c.lines.map((l) => `<tr><td>${l.lineNo}</td><td>${escapeHtml(l.itemCode)}</td><td>${escapeHtml(l.itemName)}</td><td>${l.abcClass}</td>`
    + `<td>${escapeHtml(l.unit)}</td><td class="box"></td><td class="box"></td></tr>`).join('');
  const html = `<!doctype html><html><head><meta charset="utf-8"><title>${escapeHtml(c.countNumber)}</title><style>
    body{font:12px system-ui,sans-serif;margin:24px;color:#111}h1{font-size:18px;margin:0 0 4px}p{margin:2px 0}
    table{width:100%;border-collapse:collapse;margin-top:12px}th,td{border:1px solid #999;padding:6px;text-align:left}th{background:#eee}
    .box{width:110px}.sign{display:flex;gap:48px;margin-top:40px}.sign div{border-top:1px solid #999;padding-top:4px;width:180px}
    .qr{float:right;width:88px;height:88px}.qr svg{width:100%;height:100%}table{clear:both}
    </style></head><body><div class="qr">${qr}</div><h1>${escapeHtml(t('sheet.print.title'))} ${escapeHtml(c.countNumber)}</h1>
    <p>${escapeHtml(c.warehouseName)} · ${escapeHtml(formatDate(c.date))}</p><p>${escapeHtml(t('sheet.print.blind'))}</p>
    <table><thead><tr><th>#</th><th>${escapeHtml(t('sheet.print.code'))}</th><th>${escapeHtml(t('sheet.cols.item'))}</th><th>ABC</th>
    <th>${escapeHtml(t('sheet.print.unit'))}</th><th>${escapeHtml(t('sheet.cols.counted'))}</th><th>${escapeHtml(t('sheet.cols.notes'))}</th></tr></thead>
    <tbody>${rows}</tbody></table><div class="sign"><div>${escapeHtml(t('sheet.print.counter'))}</div><div>${escapeHtml(t('sheet.print.checker'))}</div></div></body></html>`;
  const frame = document.createElement('iframe');
  Object.assign(frame.style, { position: 'fixed', width: '0', height: '0', border: '0' });
  document.body.appendChild(frame);
  const doc = frame.contentWindow?.document;
  if (!doc) return;
  doc.open();
  doc.write(html);
  doc.close();
  setTimeout(() => { frame.contentWindow?.focus(); frame.contentWindow?.print(); setTimeout(() => frame.remove(), 1000); }, 100);
}

export default function CountSheetDialog({ id, canEdit, onClose }: { id: string; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation('cyclecount');
  const queryClient = useQueryClient();
  const { data: c } = useQuery({ queryKey: ['cycle-counts', 'sheet', id], queryFn: async () => (await api.get<CountDetail>(`${CC_BASE}/${id}`)).data });
  const [counts, setCounts] = useState<Record<string, { qty: string; notes: string; previous: PreviousCount }>>({});
  const [countedBy, setCountedBy] = useState<string | null>(null);
  const [loaded, setLoaded] = useState('');
  const [cancelReason, setCancelReason] = useState<string | null>(null);
  const [error, setError] = useState('');
  const loadSheet = (c: CountDetail) => {
    setLoaded(`${c.id}:${c.status}`);
    setCounts(Object.fromEntries(c.lines.map((l) => [l.id, { qty: l.countedQty == null ? '' : String(num(l.countedQty)), notes: l.notes ?? '', previous: previousCount(l) }])));
    setCountedBy(c.countedBy ?? '');
  };
  if (c && loaded !== `${c.id}:${c.status}`) loadSheet(c);
  const open = c?.status === 'Open';
  // Stok sistem & selisih hanya setelah lembar disubmit (hitung buta) — juga disembunyikan selama lembar dimuat.
  const showResult = !!c && c.status !== 'Open';
  const editable = open && canEdit;
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['cycle-counts'] });
  const payload = () => ({
    countedBy: countedBy || null,
    lines: Object.entries(counts).map(([lineId, v]) => ({ id: lineId, countedQty: v.qty === '' ? null : Number(v.qty), notes: v.notes || null, previous: v.previous })),
  });
  const saveCounts = async () => {
    const { data } = await api.put<CountDetail>(`${CC_BASE}/${id}/counts`, payload());
    queryClient.setQueryData(['cycle-counts', 'sheet', id], data);
    // Perbarui nilai pembanding juga bila langkah submit sesudah simpan gagal.
    loadSheet(data);
  };
  const saveError = (err: unknown) => {
    if ((err as { response?: { status?: number } }).response?.status === 409) refresh();
    setError(errorMessage(err, t('common.failed')));
  };
  const save = useMutation({
    mutationFn: saveCounts,
    onSuccess: () => { toast.success(t('sheet.saved')); setError(''); refresh(); },
    onError: saveError,
  });
  const submit = useMutation({
    mutationFn: async () => { await saveCounts(); return (await api.post<CountDetail>(`${CC_BASE}/${id}/submit`)).data; },
    onSuccess: (res) => { toast.success(t('sheet.submitted', { number: res.opnameNumber })); setError(''); refresh(); queryClient.invalidateQueries({ queryKey: ['stock-opname'] }); },
    onError: saveError,
  });
  const cancel = useMutation({
    mutationFn: () => api.post(`${CC_BASE}/${id}/cancel`, { reason: cancelReason }),
    onSuccess: () => { toast.success(t('sheet.cancelled')); setCancelReason(null); refresh(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const busy = save.isPending || submit.isPending || cancel.isPending;
  const filled = Object.values(counts).filter((v) => v.qty !== '').length;
  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle className="flex flex-wrap items-center gap-2">
            {c?.countNumber ?? t('sheet.loading')}
            {c && <StatusBadge status={c.status} label={t(`status.${c.status}`)} tone={COUNT_TONE[c.status]} />}
          </DialogTitle>
          <DialogDescription>{c ? `${c.warehouseName} · ${formatDate(c.date)}${c.opnameNumber ? ` · ${t('sheet.opname', { number: c.opnameNumber })}` : ''}` : ' '}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {open && <p className="rounded-md bg-info-subtle px-3 py-2 text-sm text-info-text">{t('sheet.blindNote')}</p>}
          {c?.cancelReason && <p className="rounded-md bg-muted px-3 py-2 text-sm">{t('sheet.cancelReasonShown', { reason: c.cancelReason })}</p>}
          {editable && (
            <Field label={t('sheet.countedBy')} className="max-w-sm"><Input disabled={busy} value={countedBy ?? ''} onChange={(e) => setCountedBy(e.target.value)} /></Field>
          )}
          <ScrollRegion label={t('sheet.tableLabel')} className="border border-border">
            <table className="w-full min-w-[720px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} text-left`}>{t('sheet.cols.item')}</th>
                  <th className={`${th} w-36 text-right`}>{t('sheet.cols.counted')}</th>
                  {showResult && <th className={`${th} text-right`}>{t('sheet.cols.system')}</th>}
                  {showResult && <th className={`${th} text-right`}>{t('sheet.cols.difference')}</th>}
                  <th className={`${th} text-left`}>{t('sheet.cols.notes')}</th>
                </tr>
              </thead>
              <tbody>
                {(c?.lines ?? []).map((l) => (
                  <tr key={l.id} className="border-t border-border align-top">
                    <td className="px-2 py-1.5">
                      <span className="flex items-center gap-1.5">
                        <StatusBadge status={l.abcClass} label={l.abcClass} tone={CLASS_TONE[l.abcClass]} dot={false} />
                        <span className="font-medium">{l.itemName}</span>
                      </span>
                      <span className="block text-xs text-muted-foreground">{l.itemCode} · {l.unit}</span>
                    </td>
                    <td className="px-2 py-1.5 text-right">
                      {editable ? (
                        <NumberInput disabled={busy} aria-label={t('sheet.countedFor', { name: l.itemName })} min={0} step="any" className="num text-right"
                          value={counts[l.id]?.qty ?? ''} onChange={(e) => setCounts((x) => ({ ...x, [l.id]: { ...x[l.id], qty: e.target.value } }))} />
                      ) : <span className="num">{l.countedQty == null ? '—' : qty(l.countedQty)}</span>}
                    </td>
                    {showResult && <td className="num px-2 py-1.5 text-right">{l.systemStock == null ? '—' : qty(l.systemStock)}</td>}
                    {showResult && (
                      <td className={cn('num px-2 py-1.5 text-right', l.isAccurate === false && 'font-medium text-danger-text')}>
                        {l.difference == null ? '—' : qty(l.difference)}
                        {num(l.varianceValue) !== 0 && <span className="block text-xs">{formatRupiah(l.varianceValue)}</span>}
                      </td>
                    )}
                    <td className="px-2 py-1.5">
                      {editable ? (
                        <Input disabled={busy} aria-label={t('sheet.notesFor', { name: l.itemName })} value={counts[l.id]?.notes ?? ''}
                          onChange={(e) => setCounts((x) => ({ ...x, [l.id]: { ...x[l.id], notes: e.target.value } }))} />
                      ) : <span className="text-xs">{l.notes ?? ''}</span>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </ScrollRegion>
          {editable && <p className="text-xs text-muted-foreground">{t('sheet.progress', { done: filled, total: c?.lines.length ?? 0 })}</p>}
          {cancelReason !== null && (
            <Field label={t('sheet.cancelReason')} required><Input value={cancelReason} onChange={(e) => setCancelReason(e.target.value)} /></Field>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {c && open && <Button variant="ghost" className="mr-auto" onClick={() => void printSheet(c, t)}><Printer aria-hidden />{t('sheet.print.button')}</Button>}
          {editable && cancelReason === null && <Button variant="ghost" className="text-danger-text" onClick={() => setCancelReason('')} disabled={busy}>{t('sheet.cancel')}</Button>}
          {cancelReason !== null && (
            <>
              <Button variant="outline" onClick={() => setCancelReason(null)}>{t('common.back')}</Button>
              <Button variant="destructive" disabled={busy || cancelReason.trim().length < 3} onClick={() => cancel.mutate()}>{t('sheet.cancelConfirm')}</Button>
            </>
          )}
          {editable && cancelReason === null && <Button variant="outline" onClick={() => save.mutate()} disabled={busy}>{t('sheet.save')}</Button>}
          {editable && cancelReason === null && (
            <Button onClick={() => submit.mutate()} disabled={busy || filled < (c?.lines.length ?? 0)}>{submit.isPending ? t('common.saving') : t('sheet.submit')}</Button>
          )}
          {!editable && <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>}
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
