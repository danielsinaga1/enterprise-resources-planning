/**
 * Detail dokumen terkendali: revisi berlaku, revisi yang sedang dikerjakan (ringkasan perubahan, berkas, pemeriksa,
 * keputusan saya, ajukan/tarik/rilis), riwayat revisi, objek terkait, dan aksi dokumen (ubah, revisi baru, tinjauan
 * berkala, usang, hapus).
 */
import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { CheckCircle2, Download, FilePlus2, Link2, Paperclip, Send, Trash2, Undo2, Upload, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatDateTime } from '@/lib/format';
import { useDebounce } from '@/hooks/useDebounce';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Textarea } from '@/components/ui/textarea';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DateInput, Field, LoadingState, StatusBadge } from '@/components/shared';
import { OptionPicker } from '@/components/purchase-cash/OptionPicker';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import {
  DOC_BASE,
  DOC_KEY,
  LINK_TYPES,
  REVISION_TONE,
  documentKey,
  downloadFile,
  errorMessage,
  fileSize,
  todayIso,
  useDocument,
  useReviewerOptions,
  type DocumentDetail,
  type LinkType,
  type Revision,
} from './common';

type Confirm = 'newRevision' | 'periodic' | 'obsolete' | 'delete' | 'release' | 'withdraw' | 'deleteRevision' | 'approve' | 'reject' | null;

export default function DocumentDetailDialog({ id, onEdit, onClose }: { id: string; onEdit: (d: DocumentDetail) => void; onClose: () => void }) {
  const { t } = useTranslation('document');
  const queryClient = useQueryClient();
  const { data: d, isLoading, error } = useDocument(id);
  const [confirm, setConfirm] = useState<Confirm>(null);
  const [copyFiles, setCopyFiles] = useState(true);
  const [releaseDate, setReleaseDate] = useState(todayIso());
  const [submitting, setSubmitting] = useState(false);

  const act = useMutation({
    mutationFn: async ({ path, body, method = 'post' }: { path: string; body?: unknown; method?: 'post' | 'put' | 'delete' }) =>
      (method === 'delete' ? await api.delete<DocumentDetail>(path) : await api[method]<DocumentDetail>(path, body ?? {})).data,
    onSuccess: (res) => {
      if (res && typeof res === 'object' && 'revisions' in res) {
        queryClient.setQueryData(documentKey(id), (old: DocumentDetail | undefined) => (old ? { ...old, ...res } : res));
      }
      queryClient.invalidateQueries({ queryKey: [DOC_KEY] });
    },
  });
  const run = async (path: string, body: unknown, success: string, method: 'post' | 'put' | 'delete' = 'post') => {
    try {
      await act.mutateAsync({ path, body, method });
      toast.success(success);
    } catch (err) {
      toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
      throw err;
    }
  };

  if (isLoading || !d) {
    return (
      <Dialog open onOpenChange={(o) => !o && onClose()}>
        <DialogContent size="doc" className={dialogShellClass}>
          <OverlayHeader><DialogTitle>{t('detail.title')}</DialogTitle><DialogDescription className="sr-only">{t('common.loading')}</DialogDescription></OverlayHeader>
          <OverlayBody>{error ? <p className="text-sm text-danger-text">{errorMessage(error, t('detail.notFound'))}</p> : <LoadingState label={t('common.loading')} />}</OverlayBody>
        </DialogContent>
      </Dialog>
    );
  }

  const active = d.status === 'Active';
  const open = d.revisions.find((r) => r.id === d.openRevisionId) ?? null;
  const history = d.revisions.filter((r) => r.id !== d.openRevisionId);
  const base = `${DOC_BASE}/${d.id}`;
  const myPending = open?.status === 'InReview' && open.reviews.some((v) => v.round === open.reviewRound && v.reviewerUserId === d.me && v.decision === 'Pending');
  const canWithdraw = !!open && ['InReview', 'Approved'].includes(open.status) && (open.submittedById === d.me || d.ownerUserId === d.me);

  return (
    <Dialog open onOpenChange={(o) => !o && !act.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-mono text-sm text-muted-foreground">{d.docNumber}</span>
            {d.releasedRevision
              ? <StatusBadge status="Released" label={t('detail.releasedRev', { rev: d.releasedRevision })} tone={active ? 'success' : 'neutral'} />
              : <StatusBadge status="Unreleased" label={t('detail.unreleased')} tone="neutral" />}
            {!active && <StatusBadge status="Obsolete" label={t('status.Obsolete')} tone="danger" />}
            {d.reviewDue && <StatusBadge status="ReviewDue" label={t('status.ReviewDue')} tone="warning" />}
            <span className="rounded-md bg-muted px-2 py-0.5 text-xs">{t(`class.${d.docClass}`)}</span>
          </div>
          <DialogTitle>{d.title}</DialogTitle>
          <DialogDescription>{[d.department, d.ownerName ? t('detail.owner', { name: d.ownerName }) : null].filter(Boolean).join(' · ') || t('detail.noOwner')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-5 [&>*]:min-w-0">
          <dl className="grid grid-cols-1 gap-x-4 gap-y-2 rounded-md bg-muted/40 p-3 text-sm sm:grid-cols-3">
            <div><dt className="text-xs text-muted-foreground">{t('detail.effective')}</dt>
              <dd>{d.releasedEffectiveDate ? t('detail.effectiveValue', { rev: d.releasedRevision, date: formatDate(d.releasedEffectiveDate) }) : '—'}</dd></div>
            <div><dt className="text-xs text-muted-foreground">{t('detail.nextReview')}</dt>
              <dd className={cn(d.reviewDue && 'font-medium text-warning-text')}>
                {d.nextReviewDate ? formatDate(d.nextReviewDate) : d.reviewIntervalMonths ? t('detail.afterRelease') : t('detail.noInterval')}
                {d.reviewIntervalMonths ? <span className="block text-xs text-muted-foreground">{t('detail.interval', { count: d.reviewIntervalMonths })}</span> : null}
              </dd></div>
            <div><dt className="text-xs text-muted-foreground">{t('detail.history')}</dt>
              <dd className="text-xs">
                <span className="block">{t('detail.createdBy', { name: d.createdByName ?? '—', at: formatDateTime(d.createdAt) })}</span>
                {d.lastReviewedAt && <span className="block">{t('detail.lastReviewed', { name: d.lastReviewedByName ?? '—', at: formatDateTime(d.lastReviewedAt) })}</span>}
                {d.obsoletedAt && <span className="block">{t('detail.obsoletedBy', { name: d.obsoletedByName ?? '—', at: formatDateTime(d.obsoletedAt) })}</span>}
              </dd></div>
            {d.description && <div className="sm:col-span-3"><dt className="text-xs text-muted-foreground">{t('form.notes')}</dt><dd className="whitespace-pre-wrap">{d.description}</dd></div>}
          </dl>
          {!active && d.obsoleteReason && <p className="rounded-md bg-danger-subtle px-3 py-2 text-sm text-danger-text">{t('detail.obsoleteBecause', { reason: d.obsoleteReason })}</p>}

          {open && (
            <OpenRevision doc={d} rev={open} busy={act.isPending} onAct={run} myPending={myPending}
              onSubmit={() => setSubmitting(true)} onWithdraw={canWithdraw ? () => setConfirm('withdraw') : undefined}
              onDelete={open.seq > 1 && open.status === 'Draft' && d.canEdit ? () => setConfirm('deleteRevision') : undefined}
              onRelease={open.status === 'Approved' && d.canRelease ? () => { setReleaseDate(open.effectiveDate ?? todayIso()); setConfirm('release'); } : undefined}
              onApprove={() => setConfirm('approve')} onReject={() => setConfirm('reject')} />
          )}

          <section aria-labelledby="doc-history" className="space-y-2">
            <h3 id="doc-history" className="text-sm font-semibold">{t('history.title', { count: history.length })}</h3>
            {history.length === 0 ? <p className="text-sm text-muted-foreground">{t('history.none')}</p> : (
              <ol className="space-y-2">
                {history.map((r) => (
                  <li key={r.id} className="rounded-md border border-border p-3 text-sm">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-mono font-semibold">{t('revision.label', { rev: r.revision })}</span>
                      <StatusBadge status={r.status} label={t(`revStatus.${r.status}`)} tone={REVISION_TONE[r.status]} />
                      {r.effectiveDate && <span className="text-xs text-muted-foreground">{t('history.effective', { date: formatDate(r.effectiveDate) })}</span>}
                      {r.releasedAt && <span className="text-xs text-muted-foreground">· {t('history.releasedBy', { name: r.releasedByName ?? '—' })}</span>}
                    </div>
                    {r.changeSummary && <p className="mt-1 whitespace-pre-wrap text-muted-foreground">{r.changeSummary}</p>}
                    <FileList doc={d} rev={r} />
                  </li>
                ))}
              </ol>
            )}
          </section>

          <LinksSection doc={d} busy={act.isPending} onAct={run} />
        </OverlayBody>
        <OverlayFooter className="flex-wrap">
          {active && d.canRelease && d.releasedRevision && !open && (
            <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setConfirm('obsolete')}>{t('actions.obsolete')}</Button>
          )}
          {active && !d.releasedRevision && d.canEdit && (
            <Button variant="ghost" className="mr-auto text-danger-text" onClick={() => setConfirm('delete')}>{t('actions.delete')}</Button>
          )}
          {active && d.canEdit && <Button variant="outline" onClick={() => onEdit(d)}>{t('actions.edit')}</Button>}
          {active && d.canEdit && d.releasedRevision && d.reviewIntervalMonths && (
            <Button variant="outline" onClick={() => setConfirm('periodic')}>{t('actions.periodic')}</Button>
          )}
          {active && d.canEdit && d.releasedRevision && !open && (
            <Button onClick={() => { setCopyFiles(true); setConfirm('newRevision'); }}><FilePlus2 aria-hidden />{t('actions.newRevision')}</Button>
          )}
          <Button variant="ghost" onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>

        <ConfirmDialog open={confirm === 'newRevision'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.newRevisionTitle', { number: d.docNumber })}
          description={t('confirm.newRevisionDescription')} confirmLabel={t('actions.newRevision')} loading={act.isPending}
          onConfirm={() => run(`${base}/revisions`, { copyFiles }, t('toast.revisionCreated'))}>
          <label className="flex items-center gap-2 text-sm">
            <Checkbox checked={copyFiles} onCheckedChange={(c) => setCopyFiles(c === true)} />{t('confirm.copyFiles', { rev: d.releasedRevision ?? '' })}
          </label>
        </ConfirmDialog>
        <ConfirmDialog open={confirm === 'periodic'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.periodicTitle', { number: d.docNumber })}
          description={t('confirm.periodicDescription', { count: d.reviewIntervalMonths ?? 0 })} confirmLabel={t('actions.periodic')} loading={act.isPending}
          onConfirm={() => run(`${base}/periodic-review`, {}, t('toast.periodic'))} />
        <ConfirmDialog open={confirm === 'obsolete'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.obsoleteTitle', { number: d.docNumber })}
          description={t('confirm.obsoleteDescription')} confirmLabel={t('actions.obsolete')} requireReason={{ label: t('confirm.obsoleteReason') }}
          loading={act.isPending} onConfirm={(reason) => run(`${base}/obsolete`, { reason }, t('toast.obsolete'))} />
        <ConfirmDialog open={confirm === 'delete'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.deleteTitle', { number: d.docNumber })}
          description={t('confirm.deleteDescription')} confirmLabel={t('actions.delete')} loading={act.isPending}
          onConfirm={async () => {
            try {
              await api.delete(base);
              toast.success(t('toast.deleted'));
              queryClient.invalidateQueries({ queryKey: [DOC_KEY] });
              onClose();
            } catch (err) {
              toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
              throw err;
            }
          }} />
        {open && (
          <>
            <ConfirmDialog open={confirm === 'release'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.releaseTitle', { number: d.docNumber, rev: open.revision })}
              description={d.releasedRevision ? t('confirm.releaseSupersedes', { rev: d.releasedRevision }) : t('confirm.releaseFirst')}
              confirmLabel={t('actions.release')} loading={act.isPending}
              onConfirm={() => run(`${base}/revisions/${open.id}/release`, { effectiveDate: releaseDate }, t('toast.released', { rev: open.revision }))}>
              <Field label={t('confirm.effectiveDate')}><DateInput value={releaseDate} onChange={setReleaseDate} /></Field>
            </ConfirmDialog>
            <ConfirmDialog open={confirm === 'withdraw'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.withdrawTitle', { rev: open.revision })}
              description={t('confirm.withdrawDescription')} confirmLabel={t('actions.withdraw')} loading={act.isPending}
              onConfirm={() => run(`${base}/revisions/${open.id}/withdraw`, {}, t('toast.withdrawn'))} />
            <ConfirmDialog open={confirm === 'deleteRevision'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger"
              title={t('confirm.deleteRevisionTitle', { rev: open.revision })} description={t('confirm.deleteRevisionDescription')}
              confirmLabel={t('actions.deleteRevision')} loading={act.isPending}
              onConfirm={() => run(`${base}/revisions/${open.id}`, undefined, t('toast.revisionDeleted'), 'delete')} />
            <ConfirmDialog open={confirm === 'approve'} onOpenChange={(o) => !o && setConfirm(null)} title={t('confirm.approveTitle', { rev: open.revision })}
              description={t('confirm.approveDescription')} confirmLabel={t('actions.approve')} loading={act.isPending}
              onConfirm={() => run(`${DOC_BASE}/reviews/${open.id}`, { decision: 'Approved' }, t('toast.approved'))} />
            <ConfirmDialog open={confirm === 'reject'} onOpenChange={(o) => !o && setConfirm(null)} tone="danger" title={t('confirm.rejectTitle', { rev: open.revision })}
              description={t('confirm.rejectDescription')} confirmLabel={t('actions.reject')} requireReason={{ label: t('confirm.rejectNote') }}
              loading={act.isPending} onConfirm={(note) => run(`${DOC_BASE}/reviews/${open.id}`, { decision: 'Rejected', note }, t('toast.rejected'))} />
            {submitting && <SubmitDialog doc={d} rev={open} onClose={() => setSubmitting(false)} />}
          </>
        )}
      </DialogContent>
    </Dialog>
  );
}

function FileList({ doc, rev, onDelete }: { doc: DocumentDetail; rev: Revision; onDelete?: (fileId: string) => void }) {
  const { t } = useTranslation('document');
  if (rev.files.length === 0) return <p className="mt-1 text-xs text-muted-foreground">{t('files.none')}</p>;
  return (
    <ul className="mt-2 space-y-1">
      {rev.files.map((f) => (
        <li key={f.id} className="flex flex-wrap items-center gap-2 text-sm">
          <Paperclip className="size-3.5 text-muted-foreground" aria-hidden />
          <button type="button" className="min-w-0 truncate text-primary underline-offset-2 hover:underline"
            onClick={() => void downloadFile(doc.id, rev.id, f, t('files.downloadFailed'))}>
            {f.fileName}
          </button>
          <span className="text-xs text-muted-foreground">{fileSize(f.fileSize)}</span>
          <Download className="size-3.5 text-muted-foreground" aria-hidden />
          {onDelete && (
            <Button variant="ghost" size="icon" className="size-7 max-sm:size-11" aria-label={t('files.delete', { name: f.fileName })} onClick={() => onDelete(f.id)}>
              <Trash2 aria-hidden />
            </Button>
          )}
        </li>
      ))}
    </ul>
  );
}

function OpenRevision({ doc, rev, busy, myPending, onAct, onSubmit, onWithdraw, onDelete, onRelease, onApprove, onReject }: {
  doc: DocumentDetail; rev: Revision; busy: boolean; myPending: boolean;
  onAct: (path: string, body: unknown, success: string, method?: 'post' | 'put' | 'delete') => Promise<void>;
  onSubmit: () => void; onWithdraw?: () => void; onDelete?: () => void; onRelease?: () => void; onApprove: () => void; onReject: () => void;
}) {
  const { t } = useTranslation('document');
  const queryClient = useQueryClient();
  const draft = rev.status === 'Draft' && doc.canEdit;
  const [summary, setSummary] = useState(rev.changeSummary ?? '');
  const [effective, setEffective] = useState(rev.effectiveDate ?? '');
  const [uploading, setUploading] = useState(false);
  const fileInput = useRef<HTMLInputElement>(null);
  useEffect(() => { setSummary(rev.changeSummary ?? ''); setEffective(rev.effectiveDate ?? ''); }, [rev.changeSummary, rev.effectiveDate]);
  const dirty = (summary.trim() || null) !== (rev.changeSummary ?? null) || (effective || null) !== (rev.effectiveDate ?? null);
  const base = `${DOC_BASE}/${doc.id}/revisions/${rev.id}`;
  // Revisi setelah yang pertama wajib punya ringkasan perubahan (backend menolak ajuan tanpa ringkasan).
  const needsSummary = rev.seq > 1 && !summary.trim();
  const save = () => onAct(base, { changeSummary: summary.trim() || null, effectiveDate: effective || null }, t('toast.revisionSaved'), 'put');
  // Ringkasan/tanggal berlaku yang sudah diketik tapi belum disimpan ikut disimpan dulu, supaya yang diajukan sama dengan yang terlihat.
  const submit = async () => {
    if (dirty) {
      try { await save(); } catch { return; }
    }
    onSubmit();
  };
  const round = rev.reviews.filter((v) => v.round === rev.reviewRound);
  const pastRounds = rev.reviews.filter((v) => v.round !== rev.reviewRound && v.decision !== 'Pending');

  const upload = async (files: FileList | null) => {
    if (!files || files.length === 0) return;
    setUploading(true);
    try {
      let last: DocumentDetail | null = null;
      for (const file of Array.from(files)) {
        const fd = new FormData();
        fd.append('file', file);
        last = (await api.post<DocumentDetail>(`${base}/files`, fd, { headers: { 'Content-Type': 'multipart/form-data' } })).data;
      }
      if (last) queryClient.setQueryData(documentKey(doc.id), (old: DocumentDetail | undefined) => (old ? { ...old, ...last } : last));
      toast.success(t('files.uploaded', { count: files.length }));
    } catch (err) {
      toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
    } finally {
      setUploading(false);
      if (fileInput.current) fileInput.current.value = '';
    }
  };

  return (
    <section aria-labelledby="doc-open" className="space-y-3 rounded-md border border-primary/40 p-3">
      <div className="flex flex-wrap items-center gap-2">
        <h3 id="doc-open" className="text-sm font-semibold">{t('revision.openTitle', { rev: rev.revision })}</h3>
        <StatusBadge status={rev.status} label={t(`revStatus.${rev.status}`)} tone={REVISION_TONE[rev.status]} />
        <span className="text-xs text-muted-foreground">{t('revision.createdBy', { name: rev.createdByName ?? '—', at: formatDateTime(rev.createdAt) })}</span>
      </div>
      <p className="text-xs text-muted-foreground">{t(`revision.hint.${rev.status}`)}</p>

      {draft ? (
        <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-[minmax(0,1fr)_11rem]">
          <Field label={t('revision.changeSummary')} required={rev.seq > 1} hint={rev.seq > 1 ? t('revision.changeSummaryHint') : t('revision.firstHint')}>
            <Textarea rows={2} value={summary} maxLength={2000} onChange={(e) => setSummary(e.target.value)} />
          </Field>
          <Field label={t('revision.effectiveDate')} hint={t('revision.effectiveHint')}>
            <DateInput value={effective} onChange={setEffective} />
          </Field>
          {dirty && (
            <div className="sm:col-span-2">
              <Button size="sm" variant="outline" disabled={busy}
                onClick={() => void save().catch(() => undefined)}>
                {t('revision.save')}
              </Button>
            </div>
          )}
        </div>
      ) : rev.changeSummary ? (
        <p className="whitespace-pre-wrap text-sm"><span className="text-muted-foreground">{t('revision.changeSummary')}: </span>{rev.changeSummary}</p>
      ) : null}

      <div>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h4 className="text-xs font-medium text-muted-foreground">{t('files.title', { count: rev.files.length })}</h4>
          {draft && (
            <>
              <input ref={fileInput} type="file" multiple accept="application/pdf,image/jpeg,image/png,image/webp" className="sr-only" id={`doc-upload-${rev.id}`}
                onChange={(e) => void upload(e.target.files)} />
              <Button size="sm" variant="outline" disabled={uploading || busy} onClick={() => fileInput.current?.click()}>
                <Upload aria-hidden />{uploading ? t('files.uploading') : t('files.upload')}
              </Button>
            </>
          )}
        </div>
        <FileList doc={doc} rev={rev} onDelete={draft ? (fid) => void onAct(`${base}/files/${fid}`, undefined, t('files.deleted'), 'delete').catch(() => undefined) : undefined} />
        {draft && <p className="mt-1 text-xs text-muted-foreground">{t('files.hint')}</p>}
      </div>

      {(round.length > 0 || pastRounds.length > 0) && (
        <div>
          <h4 className="text-xs font-medium text-muted-foreground">{t('review.title', { round: rev.reviewRound })}</h4>
          <ul className="mt-1 space-y-1 text-sm">
            {round.map((v) => (
              <li key={v.id} className="flex flex-wrap items-center gap-x-2">
                {v.decision === 'Approved' ? <CheckCircle2 className="size-4 text-success-text" aria-hidden />
                  : v.decision === 'Rejected' ? <XCircle className="size-4 text-danger-text" aria-hidden />
                    : <span className="inline-block size-4 rounded-full border-2 border-border" aria-hidden />}
                <span>{v.reviewerName}</span>
                <span className="text-xs text-muted-foreground">{t(`review.decision.${v.decision}`)}{v.decidedAt ? ` · ${formatDateTime(v.decidedAt)}` : ''}</span>
                {v.note && <span className="w-full pl-6 text-xs text-muted-foreground">“{v.note}”</span>}
              </li>
            ))}
          </ul>
          {pastRounds.some((v) => v.decision === 'Rejected') && (
            <div className="mt-2 rounded-md bg-muted/50 p-2 text-xs">
              {pastRounds.filter((v) => v.decision === 'Rejected').map((v) => (
                <p key={v.id}>{t('review.pastRejection', { round: v.round, name: v.reviewerName, note: v.note ?? '—' })}</p>
              ))}
            </div>
          )}
        </div>
      )}

      <div className="flex flex-wrap gap-2">
        {myPending && (
          <>
            <Button size="sm" onClick={onApprove} disabled={busy}><CheckCircle2 aria-hidden />{t('actions.approve')}</Button>
            <Button size="sm" variant="outline" className="text-danger-text" onClick={onReject} disabled={busy}><XCircle aria-hidden />{t('actions.reject')}</Button>
          </>
        )}
        {draft && <Button size="sm" onClick={() => void submit()} disabled={busy || rev.files.length === 0 || needsSummary}><Send aria-hidden />{t('actions.submit')}</Button>}
        {onRelease && <Button size="sm" onClick={onRelease} disabled={busy}>{t('actions.release')}</Button>}
        {onWithdraw && <Button size="sm" variant="outline" onClick={onWithdraw} disabled={busy}><Undo2 aria-hidden />{t('actions.withdraw')}</Button>}
        {onDelete && <Button size="sm" variant="ghost" className="text-danger-text" onClick={onDelete} disabled={busy}>{t('actions.deleteRevision')}</Button>}
        {rev.status === 'Approved' && !onRelease && <p className="text-xs text-muted-foreground">{t('revision.needsRelease')}</p>}
        {draft && rev.files.length === 0 && <p className="text-xs text-muted-foreground">{t('revision.needsFile')}</p>}
        {draft && needsSummary && <p className="text-xs text-muted-foreground">{t('revision.needsSummary')}</p>}
      </div>
    </section>
  );
}

function SubmitDialog({ doc, rev, onClose }: { doc: DocumentDetail; rev: Revision; onClose: () => void }) {
  const { t } = useTranslation('document');
  const queryClient = useQueryClient();
  const { data: users, isLoading } = useReviewerOptions();
  const [picked, setPicked] = useState<Set<string>>(() => new Set(
    rev.reviews.filter((v) => v.round === rev.reviewRound).map((v) => v.reviewerUserId).filter((u) => u !== doc.me)));
  const [error, setError] = useState('');
  const candidates = (users ?? []).filter((u) => u.id !== doc.me);
  const submit = useMutation({
    mutationFn: async () => (await api.post<DocumentDetail>(`${DOC_BASE}/${doc.id}/revisions/${rev.id}/submit`, { reviewerIds: [...picked] })).data,
    onSuccess: (res) => {
      queryClient.setQueryData(documentKey(doc.id), (old: DocumentDetail | undefined) => (old ? { ...old, ...res } : res));
      queryClient.invalidateQueries({ queryKey: [DOC_KEY] });
      toast.success(t('toast.submitted', { count: picked.size }));
      onClose();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !submit.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('submit.title', { number: doc.docNumber, rev: rev.revision })}</DialogTitle>
          <DialogDescription>{t('submit.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {isLoading ? <LoadingState label={t('common.loading')} /> : candidates.length === 0 ? (
            <p className="text-sm text-muted-foreground">{t('submit.noReviewers')}</p>
          ) : (
            <fieldset>
              <legend className="mb-2 text-sm font-medium">{t('submit.reviewers')}</legend>
              <ul className="max-h-72 space-y-1 overflow-y-auto rounded-md border border-border p-2">
                {candidates.map((u) => (
                  <li key={u.id}>
                    <label className="flex cursor-pointer items-center gap-2 rounded px-1 py-1.5 text-sm hover:bg-muted/50 max-sm:min-h-11">
                      <Checkbox checked={picked.has(u.id)} onCheckedChange={(c) => setPicked((prev) => {
                        const next = new Set(prev);
                        if (c === true) next.add(u.id); else next.delete(u.id);
                        return next;
                      })} />
                      <span>{u.name}</span><span className="text-xs text-muted-foreground">{u.username}</span>
                    </label>
                  </li>
                ))}
              </ul>
            </fieldset>
          )}
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={submit.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => { setError(''); submit.mutate(); }} disabled={picked.size === 0 || submit.isPending}>
            {submit.isPending ? t('common.saving') : t('submit.confirm', { count: picked.size })}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function LinksSection({ doc, busy, onAct }: {
  doc: DocumentDetail; busy: boolean; onAct: (path: string, body: unknown, success: string, method?: 'post' | 'put' | 'delete') => Promise<void>;
}) {
  const { t } = useTranslation('document');
  const [type, setType] = useState<LinkType>('InventoryItem');
  const [objectId, setObjectId] = useState('');
  const [search, setSearch] = useState('');
  const q = useDebounce(search, 300);
  const editable = doc.status === 'Active' && doc.canEdit;
  const { data: options, isFetching } = useQuery({
    queryKey: [DOC_KEY, 'link-options', type, q],
    queryFn: async () => (await api.get<Array<{ id: string; code: string | null; name: string }>>(`${DOC_BASE}/link-options`, { params: { objectType: type, search: q } })).data,
    enabled: editable,
  });
  return (
    <section aria-labelledby="doc-links" className="space-y-2">
      <h3 id="doc-links" className="text-sm font-semibold">{t('links.title', { count: doc.links.length })}</h3>
      <p className="text-xs text-muted-foreground">{t('links.hint')}</p>
      {doc.links.length === 0 ? <p className="text-sm text-muted-foreground">{t('links.none')}</p> : (
        <ul className="divide-y divide-border rounded-md border border-border">
          {doc.links.map((l) => (
            <li key={l.id} className="flex flex-wrap items-center gap-2 px-3 py-2 text-sm">
              <Link2 className="size-3.5 text-muted-foreground" aria-hidden />
              <span className="text-xs text-muted-foreground">{t(`links.types.${l.objectType}`)}</span>
              <span>{[l.objectCode, l.objectName].filter(Boolean).join(' · ') || t('links.missing')}</span>
              {editable && (
                <Button variant="ghost" size="icon" className="ml-auto size-7 max-sm:size-11" disabled={busy}
                  aria-label={t('links.remove', { name: l.objectName ?? l.objectCode ?? '' })}
                  onClick={() => void onAct(`${DOC_BASE}/${doc.id}/links/${l.id}`, undefined, t('links.removed'), 'delete').catch(() => undefined)}>
                  <Trash2 aria-hidden />
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {editable && (
        <div className="grid min-w-0 grid-cols-1 items-end gap-2 sm:grid-cols-[11rem_minmax(0,1fr)_auto]">
          <Field label={t('links.type')}>
            {(control) => (
              <Select value={type} onValueChange={(v) => { setType(v as LinkType); setObjectId(''); setSearch(''); }}>
                <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                <SelectContent>{LINK_TYPES.map((k) => <SelectItem key={k} value={k}>{t(`links.types.${k}`)}</SelectItem>)}</SelectContent>
              </Select>
            )}
          </Field>
          <Field label={t('links.object')}>
            {(control) => (
              <OptionPicker {...control} value={objectId} onChange={setObjectId} onSearchChange={setSearch} loading={isFetching}
                options={(options ?? []).map((o) => ({ value: o.id, label: [o.code, o.name].filter(Boolean).join(' · ') }))}
                placeholder={t('links.objectPlaceholder')} />
            )}
          </Field>
          <Button variant="outline" disabled={!objectId || busy}
            onClick={() => void onAct(`${DOC_BASE}/${doc.id}/links`, { objectType: type, objectId }, t('links.added')).then(() => setObjectId('')).catch(() => undefined)}>
            {t('links.add')}
          </Button>
        </div>
      )}
    </section>
  );
}
