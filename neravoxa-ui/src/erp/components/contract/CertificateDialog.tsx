/**
 * Sertifikat progres subkontrak (BAP): kuantitas kumulatif s.d. tanggal per baris BOQ → nilai periode (dikurangi sertifikat
 * sah sebelumnya), retensi, perkiraan invoice. Draft bisa diubah/dihapus; "Sahkan" (kapabilitas) membuat invoice pembelian.
 * Sertifikat sah terakhir bisa dibatalkan beserta invoice-nya (selama retensinya belum dilepas).
 */
import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { BadgeCheck } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime, formatNumber, formatRupiah } from '@/lib/format';
import { Link } from '@/lib/router';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DateInput, Field, LoadingState, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { CERT_TONE, KTR_BASE, KTR_KEY, errorMessage, n, todayIso, type CertificateDetail, type ContractDetail } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
const toNum = (v: string) => Number(v.replace(',', '.'));
const round2 = (v: number) => Math.round(v * 100) / 100;
const qtyFmt = (v: unknown) => formatNumber(Number(v ?? 0), { maxDecimals: 3 });

export default function CertificateDialog({ contract: c, certId, canEdit, canManage, latestCertifiedSeq, onClose, onSaved }: {
  contract: ContractDetail;
  certId: string | null;
  canEdit: boolean;
  canManage: boolean;
  latestCertifiedSeq: number;
  onClose: () => void;
  onSaved: (certId: string) => void;
}) {
  const { t } = useTranslation('contract');
  const queryClient = useQueryClient();
  const base = `${KTR_BASE}/${c.id}/certificates`;
  const { data: cert, isLoading } = useQuery({
    queryKey: [KTR_KEY, 'certificate', certId],
    queryFn: async () => (await api.get<CertificateDetail>(`${base}/${certId}`)).data,
    enabled: !!certId,
  });
  const [certDate, setCertDate] = useState(todayIso());
  const [notes, setNotes] = useState('');
  const [qty, setQty] = useState<Record<string, string>>(() =>
    Object.fromEntries(c.lines.map((l) => [l.id, String(n(l.certifiedQty))])));
  const [error, setError] = useState('');
  const [confirm, setConfirm] = useState<'certify' | 'cancel' | 'delete' | null>(null);

  useEffect(() => {
    if (!cert) return;
    setCertDate(cert.certDate);
    setNotes(cert.notes ?? '');
    setQty(Object.fromEntries(cert.lines.map((l) => [l.contractLineId, String(n(l.qtyToDate))])));
  }, [cert]);

  const isNew = !certId;
  const editable = canEdit && c.status === 'Active' && (isNew || cert?.status === 'Draft');
  const refresh = () => {
    queryClient.invalidateQueries({ queryKey: [KTR_KEY] });
    queryClient.invalidateQueries({ queryKey: ['purchase-invoices'] });
  };

  // Pratinjau klien (server menghitung ulang saat simpan & sah).
  const rows = c.lines.map((l) => {
    const prevQty = n(l.certifiedQty);
    const prevAmount = n(l.certifiedAmount);
    const raw = qty[l.id] ?? '';
    const q = raw.trim() === '' ? prevQty : toNum(raw);
    const toDate = round2(q * n(l.rate));
    const err = Number.isNaN(q) ? t('cert.errors.number')
      : q + 0.0005 < prevQty ? t('cert.errors.belowCertified', { qty: qtyFmt(prevQty), unit: l.unit })
        : q > n(l.quantity) + 0.0005 ? t('cert.errors.overBoq', { qty: qtyFmt(l.quantity), unit: l.unit }) : null;
    return { l, prevQty, prevAmount, q, toDate, period: toDate - prevAmount, err, pct: n(l.quantity) > 0 ? (q / n(l.quantity)) * 100 : 0 };
  });
  const gross = round2(rows.reduce((s, r) => s + r.period, 0));
  const retention = round2((gross * n(c.retentionPct)) / 100);
  const ppn = round2((gross * n(c.taxPct)) / 100);
  const pph = round2((gross * n(c.pphPct)) / 100);
  const invoiceEstimate = gross + ppn - pph - retention;
  const hasErrors = rows.some((r) => r.err);

  const body = () => ({
    certDate,
    notes: notes.trim() || null,
    lines: rows.map((r) => ({ contractLineId: r.l.id, qtyToDate: r.q })),
  });
  const saveDraft = useMutation({
    mutationFn: async () => (isNew
      ? await api.post<CertificateDetail>(base, body())
      : await api.put<CertificateDetail>(`${base}/${certId}`, body())).data,
  });
  const certify = useMutation({
    mutationFn: async (id: string) => (await api.post<CertificateDetail>(`${base}/${id}/certify`, {})).data,
  });
  const cancel = useMutation({
    mutationFn: async (reason: string) => (await api.post<CertificateDetail>(`${base}/${certId}/cancel`, { reason })).data,
  });
  const remove = useMutation({ mutationFn: async () => api.delete(`${base}/${certId}`) });
  const busy = saveDraft.isPending || certify.isPending || cancel.isPending || remove.isPending;

  const onSaveDraft = async () => {
    setError('');
    try {
      const d = await saveDraft.mutateAsync();
      toast.success(t('cert.toastSaved', { number: d.certNumber }));
      refresh();
      queryClient.setQueryData([KTR_KEY, 'certificate', d.id], d);
      if (isNew) onSaved(d.id);
    } catch (err) {
      setError(errorMessage(err, t('common.failed')));
    }
  };
  const onCertify = async () => {
    setError('');
    let draftId = certId;
    try {
      // Simpan perubahan Draft dulu agar yang disahkan sama dengan yang terlihat.
      if (editable) draftId = (await saveDraft.mutateAsync()).id;
      const d = await certify.mutateAsync(draftId!);
      toast.success(t('cert.toastCertified', { number: d.certNumber, invoice: d.invoiceNumber ?? '—' }));
      refresh();
      queryClient.setQueryData([KTR_KEY, 'certificate', d.id], d);
      if (isNew) onSaved(d.id);
    } catch (err) {
      const msg = errorMessage(err, t('common.failed'));
      setError(msg);
      toast.error(msg, { duration: 10_000 });
      // Draft baru sudah tersimpan walau pengesahan gagal: lanjutkan dari Draft itu.
      if (isNew && draftId) {
        refresh();
        onSaved(draftId);
      }
      throw err;
    }
  };

  if (certId && (isLoading || !cert)) {
    return (
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent size="lg" className={dialogShellClass}>
          <OverlayHeader><DialogTitle>{t('cert.dialogTitle')}</DialogTitle><DialogDescription className="sr-only">{t('common.loading')}</DialogDescription></OverlayHeader>
          <OverlayBody><LoadingState label={t('common.loading')} /></OverlayBody>
        </DialogContent>
      </Dialog>
    );
  }

  const status = cert?.status ?? 'Draft';
  const canCancel = canManage && cert?.status === 'Certified' && cert.seq === latestCertifiedSeq;
  const title = cert ? t('cert.titleExisting', { number: cert.certNumber }) : t('cert.titleNew', { number: c.contractNumber });

  return (
    <Dialog open onOpenChange={(o) => !o && !busy && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-mono text-sm text-muted-foreground">{c.contractNumber}</span>
            <StatusBadge status={status} label={t(`certStatus.${status}`)} tone={CERT_TONE[status]} />
          </div>
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>{t('cert.description', { supplier: c.partyName, pct: formatNumber(c.retentionPct, { maxDecimals: 2 }) })}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4 [&>*]:min-w-0">
          {editable ? (
            <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-[12rem_minmax(0,1fr)]">
              <Field label={t('cert.date')} required hint={t('cert.dateHint')}><DateInput value={certDate} onChange={setCertDate} /></Field>
              <Field label={t('cert.notes')}><Input value={notes} maxLength={1000} onChange={(e) => setNotes(e.target.value)} placeholder={t('cert.notesPlaceholder')} /></Field>
            </div>
          ) : cert && (
            <dl className="grid grid-cols-1 gap-x-4 gap-y-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-3">
              <div><dt className="text-xs text-muted-foreground">{t('cert.date')}</dt><dd>{formatDate(cert.certDate)}</dd></div>
              <div>
                <dt className="text-xs text-muted-foreground">{t('cert.invoice')}</dt>
                <dd>{cert.invoiceNumber ? (
                  <Link to={`/purchase?q=${encodeURIComponent(cert.invoiceNumber)}`} className="font-mono text-primary underline-offset-2 hover:underline">{cert.invoiceNumber}</Link>
                ) : '—'}{cert.invoiceTotal != null && <span className="num"> · {formatRupiah(cert.invoiceTotal)}</span>}</dd>
              </div>
              <div>
                <dt className="text-xs text-muted-foreground">{t('cert.certifiedBy')}</dt>
                <dd>{cert.certifiedAt ? `${cert.certifiedByName ?? '—'} · ${formatDateTime(cert.certifiedAt)}` : '—'}</dd>
              </div>
              {cert.notes && <div className="sm:col-span-3"><dt className="text-xs text-muted-foreground">{t('cert.notes')}</dt><dd>{cert.notes}</dd></div>}
            </dl>
          )}
          {cert?.status === 'Cancelled' && (
            <p className="rounded-md bg-muted/50 px-3 py-2 text-sm">
              {t('cert.cancelledBecause', { name: cert.cancelledByName ?? '—', at: formatDateTime(cert.cancelledAt), reason: cert.cancelReason ?? '—' })}
            </p>
          )}

          <ScrollRegion label={t('cert.linesLabel')} className="relative border border-border">
            <table className="w-full min-w-[44rem] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th scope="col" className={`${th} text-left`}>{t('lines.description')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('lines.boqQty')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('cert.previousQty')}</th>
                  <th scope="col" className={`${th} w-36 text-right`}>{t('cert.qtyToDate')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('cert.amountToDate')}</th>
                  <th scope="col" className={`${th} text-right`}>{t('cert.period')}</th>
                </tr>
              </thead>
              <tbody>
                {editable ? rows.map((r) => (
                  <tr key={r.l.id} className={cn('border-t border-border align-top', r.err && 'bg-danger-subtle/40')}>
                    <th scope="row" className="px-2 py-1.5 text-left font-normal">
                      <span className="block">{r.l.lineNo}. {r.l.description}</span>
                      <span className="block text-xs text-muted-foreground">{formatRupiah(r.l.rate)} / {r.l.unit}</span>
                    </th>
                    <td className="num px-2 py-1.5 text-right whitespace-nowrap">{qtyFmt(r.l.quantity)} <span className="font-sans text-xs text-muted-foreground">{r.l.unit}</span></td>
                    <td className="num px-2 py-1.5 text-right">{qtyFmt(r.prevQty)}</td>
                    <td className="px-2 py-1.5">
                      <Field label={t('cert.qtyFor', { description: r.l.description })} hideLabel error={r.err ?? undefined}>
                        <NumberInput min={r.prevQty} max={n(r.l.quantity)} step="any" className="num text-right" value={qty[r.l.id] ?? ''}
                          onChange={(e) => setQty((prev) => ({ ...prev, [r.l.id]: e.target.value }))} />
                      </Field>
                      <span className="mt-0.5 block text-right text-xs text-muted-foreground">{formatNumber(r.pct, { maxDecimals: 1 })}%</span>
                    </td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(r.toDate)}</td>
                    <td className={cn('num px-2 py-1.5 text-right', r.period > 0 && 'font-medium')}>{formatRupiah(r.period)}</td>
                  </tr>
                )) : cert?.lines.map((l) => (
                  <tr key={l.contractLineId} className="border-t border-border align-top">
                    <th scope="row" className="px-2 py-1.5 text-left font-normal">
                      <span className="block">{l.lineNo}. {l.description}</span>
                      <span className="block text-xs text-muted-foreground">{formatRupiah(l.rate)} / {l.unit}</span>
                    </th>
                    <td className="num px-2 py-1.5 text-right whitespace-nowrap">{qtyFmt(l.quantity)} <span className="font-sans text-xs text-muted-foreground">{l.unit}</span></td>
                    <td className="num px-2 py-1.5 text-right">{n(l.rate) > 0 ? qtyFmt(n(l.previousAmount) / n(l.rate)) : '—'}</td>
                    <td className="num px-2 py-1.5 text-right">{qtyFmt(l.qtyToDate)}<span className="block text-xs text-muted-foreground">{formatNumber(l.progressPct ?? 0, { maxDecimals: 1 })}%</span></td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(l.amountToDate)}</td>
                    <td className="num px-2 py-1.5 text-right">{formatRupiah(l.amount)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </ScrollRegion>

          <dl className="ml-auto grid w-full max-w-sm grid-cols-[1fr_auto] gap-x-4 gap-y-1 text-sm">
            <dt className="text-muted-foreground">{t('cert.grossPeriod')}</dt>
            <dd className="num text-right font-medium">{formatRupiah(editable ? gross : cert?.grossAmount ?? 0)}</dd>
            <dt className="text-muted-foreground">{t('cert.retentionLine', { pct: formatNumber(c.retentionPct, { maxDecimals: 2 }) })}</dt>
            <dd className="num text-right">−{formatRupiah(editable ? retention : cert?.retentionAmount ?? 0)}</dd>
            {editable && (
              <>
                <dt className="text-muted-foreground">{t('cert.ppnLine', { pct: formatNumber(c.taxPct, { maxDecimals: 2 }) })}</dt>
                <dd className="num text-right">{formatRupiah(ppn)}</dd>
                {pph > 0 && (
                  <>
                    <dt className="text-muted-foreground">{t('cert.pphLine', { pct: formatNumber(c.pphPct, { maxDecimals: 2 }) })}</dt>
                    <dd className="num text-right">−{formatRupiah(pph)}</dd>
                  </>
                )}
                <dt className="font-medium">{t('cert.invoiceEstimate')}</dt>
                <dd className="num text-right font-semibold">{formatRupiah(invoiceEstimate)}</dd>
              </>
            )}
          </dl>
          {editable && <p className="text-xs text-muted-foreground">{t('cert.estimateNote')}</p>}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {editable && !isNew && (
            <Button variant="ghost" className="mr-auto text-danger-text" disabled={busy} onClick={() => setConfirm('delete')}>{t('cert.delete')}</Button>
          )}
          {canCancel && <Button variant="ghost" className="mr-auto text-danger-text" disabled={busy} onClick={() => setConfirm('cancel')}>{t('cert.cancel')}</Button>}
          {editable && (
            <Button variant="outline" disabled={busy || hasErrors || !certDate} onClick={() => void onSaveDraft()}>
              {saveDraft.isPending && !certify.isPending ? t('common.saving') : t('cert.saveDraft')}
            </Button>
          )}
          {editable && canManage && (
            <Button disabled={busy || hasErrors || !certDate || gross <= 0} onClick={() => setConfirm('certify')}><BadgeCheck aria-hidden />{t('cert.certify')}</Button>
          )}
          {editable && !canManage && <p className="w-full text-xs text-muted-foreground sm:w-auto">{t('cert.needsManager')}</p>}
          <Button variant={editable ? 'ghost' : 'default'} onClick={onClose} disabled={busy}>{t('common.close')}</Button>
        </OverlayFooter>

        <ConfirmDialog open={confirm === 'certify'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.certifyTitle')}
          description={t('confirm.certifyDescription', { gross: formatRupiah(gross), retention: formatRupiah(retention), total: formatRupiah(invoiceEstimate), supplier: c.partyName })}
          confirmLabel={t('cert.certify')} loading={busy} onConfirm={() => onCertify()} />
        <ConfirmDialog open={confirm === 'cancel'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.cancelCertTitle', { number: cert?.certNumber ?? '' })}
          description={t('confirm.cancelCertDescription', { invoice: cert?.invoiceNumber ?? '—' })} confirmLabel={t('cert.cancel')}
          requireReason={{ label: t('confirm.cancelCertReason') }} loading={busy}
          onConfirm={async (reason) => {
            try {
              const d = await cancel.mutateAsync(reason ?? '');
              toast.success(t('cert.toastCancelled', { number: d.certNumber }));
              refresh();
              queryClient.setQueryData([KTR_KEY, 'certificate', d.id], d);
            } catch (err) {
              toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
              throw err;
            }
          }} />
        <ConfirmDialog open={confirm === 'delete'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.deleteCertTitle', { number: cert?.certNumber ?? '' })}
          description={t('confirm.deleteCertDescription')} confirmLabel={t('cert.delete')} loading={busy}
          onConfirm={async () => {
            try {
              await remove.mutateAsync();
              toast.success(t('cert.toastDeleted'));
              refresh();
              onClose();
            } catch (err) {
              toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
              throw err;
            }
          }} />
      </DialogContent>
    </Dialog>
  );
}
