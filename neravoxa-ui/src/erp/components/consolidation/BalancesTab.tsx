/**
 * Neraca saldo entitas anak per periode: status impor, impor (tempel dari Excel / CSV, pratinjau, wajib seimbang), lihat baris
 * beserta akun grupnya, pemetaan akun, hapus. Induk tidak diimpor (otomatis dari buku besar).
 */
import { useMemo, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Eye, FileUp, Link2, Trash2, Upload } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDateTime } from '@/lib/format';
import { cn } from '@/lib/utils';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Textarea } from '@/components/ui/textarea';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, Field, LoadingState, RowActions, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import PeriodField from './PeriodField';
import MappingDialog from './MappingDialog';
import {
  KON_BASE, errorMessage, localAmt, parseTrialBalance, useEntities,
  type ImportDetail, type ImportStatus,
} from './common';

const PREVIEW_LIMIT = 200;

export default function BalancesTab({ period, onPeriod, canEdit }: { period: string; onPeriod: (p: string) => void; canEdit: boolean }) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey: ['consolidation', 'imports', period],
    queryFn: async () => (await api.get<{ period: string; status: 'Open' | 'Final'; entities: ImportStatus[] }>(`${KON_BASE}/imports`, { params: { period } })).data,
  });
  const entities = useEntities();
  const parent = entities.data?.find((e) => e.isParent);
  const [importing, setImporting] = useState<ImportStatus | null>(null);
  const [viewing, setViewing] = useState<ImportStatus | null>(null);
  const [mapping, setMapping] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<ImportStatus | null>(null);
  const locked = query.data?.status === 'Final';
  const editable = canEdit && !locked;
  const remove = useMutation({
    mutationFn: async (row: ImportStatus) => api.delete(`${KON_BASE}/imports/${row.entityId}/${period}`),
    onSuccess: () => { setDeleting(null); queryClient.invalidateQueries({ queryKey: ['consolidation'] }); toast.success(t('balances.deleted')); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const columns = useMemo<ColumnDef<ImportStatus>[]>(() => [
    {
      id: 'entity', header: t('balances.cols.entity'),
      cell: ({ row }) => (
        <div className="min-w-0">
          <p className="font-medium">{row.original.code}</p>
          <p className="truncate text-xs text-muted-foreground">{row.original.name} · {row.original.currencyCode}</p>
        </div>
      ),
    },
    {
      id: 'status', header: t('balances.cols.status'),
      cell: ({ row }) => row.original.importId
        ? <StatusBadge status="imported" label={t('balances.imported')} tone="success" />
        : <StatusBadge status="missing" label={t('balances.notImported')} tone="warning" />,
    },
    {
      id: 'lines', header: t('balances.cols.lines'), meta: { hideBelow: 'sm' },
      cell: ({ row }) => row.original.importId ? (
        <div>
          <span className="num">{row.original.lineCount}</span>
          {(row.original.icLineCount ?? 0) > 0 && <span className="block text-xs text-muted-foreground">{t('balances.ic', { count: row.original.icLineCount ?? 0 })}</span>}
        </div>
      ) : '—',
    },
    { id: 'debit', header: t('balances.cols.debit'), meta: { align: 'right', hideBelow: 'md' },
      cell: ({ row }) => row.original.importId ? <span className="num">{localAmt(row.original.totalDebit)}</span> : '—' },
    { id: 'credit', header: t('balances.cols.credit'), meta: { align: 'right', hideBelow: 'md' },
      cell: ({ row }) => row.original.importId ? <span className="num">{localAmt(row.original.totalCredit)}</span> : '—' },
    {
      id: 'mapping', header: t('balances.cols.mapping'),
      cell: ({ row }) => !row.original.importId ? '—' : (row.original.unmappedCount ?? 0) > 0
        ? <span className="text-warning-text">{t('balances.unmapped', { count: row.original.unmappedCount ?? 0 })}</span>
        : <span className="text-success-text">{t('balances.allMapped')}</span>,
    },
    {
      id: 'importedAt', header: t('balances.cols.importedAt'), meta: { hideBelow: 'lg' },
      cell: ({ row }) => row.original.importedAt
        ? <div className="text-xs"><p>{formatDateTime(row.original.importedAt)}</p><p className="text-muted-foreground">{row.original.importedByName ?? ''}</p></div>
        : '—',
    },
    {
      id: 'actions', header: '', meta: { align: 'right' },
      cell: ({ row }) => (
        <RowActions label={t('common.actionsFor', { name: row.original.code })} actions={[
          { label: row.original.importId ? t('balances.reimport') : t('balances.import'), icon: Upload, onSelect: () => setImporting(row.original),
            hidden: !editable || !row.original.isActive },
          { label: t('balances.view'), icon: Eye, onSelect: () => setViewing(row.original), hidden: !row.original.importId },
          { label: t('balances.map'), icon: Link2, onSelect: () => setMapping(row.original.entityId) },
          { label: t('balances.delete'), icon: Trash2, tone: 'danger', onSelect: () => setDeleting(row.original), hidden: !editable || !row.original.importId },
        ]} />
      ),
    },
  ], [t, editable]);
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-end gap-3">
        <PeriodField period={period} onChange={onPeriod} />
        {query.data && <StatusBadge status={query.data.status} label={t(`status.${query.data.status}`)} tone={locked ? 'success' : 'info'} />}
      </div>
      <p className="max-w-3xl text-sm text-muted-foreground">{t('balances.hint')}</p>
      {parent && <p className="text-sm">{t('balances.parentNote', { code: parent.code })}</p>}
      {locked && <p role="status" className="rounded-md bg-muted/50 px-3 py-2 text-sm">{t('balances.locked')}</p>}
      <DataTable label={t('balances.tableLabel')} columns={columns} data={query.data?.entities} getRowId={(r) => r.entityId} loading={query.isLoading}
        error={query.error} onRetry={() => query.refetch()} onRowClick={(r) => (r.importId ? setViewing(r) : editable && r.isActive ? setImporting(r) : undefined)}
        empty={{ title: t('balances.empty'), description: '' }} />
      {importing && (
        <ImportDialog row={importing} period={period} codes={(entities.data ?? []).map((e) => e.code)} onClose={() => setImporting(null)}
          onSaved={(res) => { setImporting(null); if (res.unmappedCount > 0) setMapping(res.entity.id); }} />
      )}
      {viewing && <DetailDialog row={viewing} period={period} onClose={() => setViewing(null)} onMap={() => { setMapping(viewing.entityId); setViewing(null); }} />}
      {mapping && <MappingDialog entityId={mapping} canEdit={canEdit} onClose={() => setMapping(null)} />}
      <ConfirmDialog open={!!deleting} onOpenChange={(o) => !o && setDeleting(null)} tone="danger"
        title={t('balances.deleteTitle', { code: deleting?.code ?? '', period })} description={t('balances.deleteDescription')}
        confirmLabel={t('balances.delete')} loading={remove.isPending} onConfirm={() => { if (deleting) remove.mutate(deleting); }} />
    </div>
  );
}

function ImportDialog({ row, period, codes, onClose, onSaved }: {
  row: ImportStatus; period: string; codes: string[]; onClose: () => void; onSaved: (res: ImportDetail) => void;
}) {
  const { t } = useTranslation('consolidation');
  const queryClient = useQueryClient();
  const fileRef = useRef<HTMLInputElement>(null);
  const [text, setText] = useState('');
  const [fileName, setFileName] = useState<string | null>(null);
  const [notes, setNotes] = useState('');
  const [error, setError] = useState('');
  const known = useMemo(() => new Set(codes.map((c) => c.toUpperCase())), [codes]);
  const parsed = useMemo(() => {
    if (!text.trim()) return null;
    const res = parseTrialBalance(text, { code: t('import.errors.code'), amount: t('import.errors.amount') });
    res.rows.forEach((r) => {
      const cp = r.counterpartyCode.trim().toUpperCase();
      if (r.error || !cp) return;
      if (cp === row.code.toUpperCase()) r.error = t('import.errors.self');
      else if (!known.has(cp)) r.error = t('import.errors.counterparty', { code: r.counterpartyCode.trim() });
    });
    return res;
  }, [text, t, known, row.code]);
  const rowErrors = parsed?.rows.filter((r) => r.error).length ?? 0;
  const diff = parsed ? Math.round((parsed.totalDebit - parsed.totalCredit) * 100) / 100 : 0;
  const ok = !!parsed && !parsed.problem && rowErrors === 0 && diff === 0;
  const save = useMutation({
    mutationFn: async () => (await api.put<ImportDetail>(`${KON_BASE}/imports/${row.entityId}/${period}`, {
      fileName, notes: notes || null,
      lines: parsed!.rows.map((r) => ({ sourceCode: r.sourceCode, sourceName: r.sourceName || null, debit: r.debit, credit: r.credit,
        counterpartyCode: r.counterpartyCode || null })),
    })).data,
    onSuccess: (res) => {
      queryClient.invalidateQueries({ queryKey: ['consolidation'] });
      const auto = res.autoMapped ? ` ${t('import.autoMapped', { count: res.autoMapped })}` : '';
      toast.success(`${t('import.saved', { code: row.code, count: res.lineCount })}${auto}`);
      onSaved(res);
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const onFile = (file: File | undefined) => {
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => { setText(String(reader.result ?? '')); setFileName(file.name); };
    reader.readAsText(file);
  };
  const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('import.title', { code: row.code, period })}</DialogTitle>
          <DialogDescription>{t('import.description')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('import.paste')} hint={t('import.pasteHint', { currency: row.currencyCode })}>
            <Textarea rows={6} className="font-mono text-xs" value={text} onChange={(e) => { setText(e.target.value); setFileName(null); }}
              placeholder={'1100\tKas\t962,50\t\t\n2100\tHutang ke induk\t\t62,50\tINDUK'} />
          </Field>
          <div className="flex flex-wrap items-center gap-2">
            <input ref={fileRef} type="file" accept=".csv,.txt,.tsv,text/csv,text/plain" className="sr-only" tabIndex={-1} aria-hidden
              onChange={(e) => { onFile(e.target.files?.[0]); e.target.value = ''; }} />
            <Button variant="outline" size="sm" onClick={() => fileRef.current?.click()}><FileUp aria-hidden />{t('import.file')}</Button>
            {fileName && <span className="text-sm text-muted-foreground">{t('import.fileName', { name: fileName })}</span>}
          </div>
          {parsed?.problem && <p role="alert" className="text-sm text-danger-text">{t(`import.errors.${parsed.problem}`)}</p>}
          {parsed && parsed.rows.length > 0 && (
            <div className="space-y-2">
              <div className="flex flex-wrap items-baseline justify-between gap-2">
                <h3 className="text-sm font-semibold">{t('import.preview', { count: parsed.rows.length })}</h3>
                <p className={cn('text-sm', diff === 0 ? 'text-success-text' : 'font-medium text-danger-text')}>
                  {t('import.totals', { debit: localAmt(parsed.totalDebit), credit: localAmt(parsed.totalCredit) })} ·{' '}
                  {diff === 0 ? t('import.balanced') : t('import.unbalanced', { diff: localAmt(diff) })}
                </p>
              </div>
              {rowErrors > 0 && <p role="alert" className="text-sm text-danger-text">{t('import.rowErrors', { count: rowErrors })}</p>}
              <ScrollRegion label={t('import.preview', { count: parsed.rows.length })} className="relative max-h-72 overflow-y-auto rounded-md border border-border">
                <table className="w-full min-w-[34rem] text-sm">
                  <thead className="sticky top-0 bg-muted">
                    <tr>
                      <th scope="col" className={`${th} text-right`}>{t('import.cols.line')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('import.cols.code')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('import.cols.name')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('import.cols.debit')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('import.cols.credit')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('import.cols.counterparty')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {parsed.rows.slice(0, PREVIEW_LIMIT).map((r) => (
                      <tr key={r.line} className={cn('border-t border-border', r.error && 'bg-danger-subtle')}>
                        <td className="num px-2 py-1 text-right text-muted-foreground">{r.line}</td>
                        <td className="px-2 py-1">{r.sourceCode}{r.error && <span className="block text-xs text-danger-text">{r.error}</span>}</td>
                        <td className="px-2 py-1">{r.sourceName}</td>
                        <td className="num px-2 py-1 text-right">{r.debit ? localAmt(r.debit) : ''}</td>
                        <td className="num px-2 py-1 text-right">{r.credit ? localAmt(r.credit) : ''}</td>
                        <td className="px-2 py-1">{r.counterpartyCode}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </ScrollRegion>
              {parsed.rows.length > PREVIEW_LIMIT && <p className="text-xs text-muted-foreground">{t('import.previewLimit')}</p>}
            </div>
          )}
          <Field label={t('import.notes')}><Input value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!ok || save.isPending}>{t('import.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function DetailDialog({ row, period, onClose, onMap }: { row: ImportStatus; period: string; onClose: () => void; onMap: () => void }) {
  const { t } = useTranslation('consolidation');
  const { data, isLoading, error } = useQuery({
    queryKey: ['consolidation', 'import-detail', row.entityId, period],
    queryFn: async () => (await api.get<ImportDetail>(`${KON_BASE}/imports/${row.entityId}/${period}`)).data,
  });
  const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('detail.title', { code: row.code, period })}</DialogTitle>
          <DialogDescription>{data ? t('detail.description', { date: formatDateTime(data.importedAt), name: data.importedByName ?? '—' }) : row.name}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          {isLoading && <LoadingState size="sm" />}
          {error && <p role="alert" className="text-sm text-danger-text">{errorMessage(error, t('common.failed'))}</p>}
          {data && (
            <>
              <p className="text-sm">
                {t('import.totals', { debit: localAmt(data.totalDebit), credit: localAmt(data.totalCredit) })}
                {data.unmappedCount > 0 && <span className="ml-2 text-warning-text">{t('balances.unmapped', { count: data.unmappedCount })}</span>}
              </p>
              <ScrollRegion label={t('detail.tableLabel', { code: row.code })} className="relative rounded-md border border-border">
                <table className="w-full min-w-[40rem] text-sm">
                  <thead className="bg-muted/50">
                    <tr>
                      <th scope="col" className={`${th} text-left`}>{t('import.cols.code')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('import.cols.debit')}</th>
                      <th scope="col" className={`${th} text-right`}>{t('import.cols.credit')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('import.cols.counterparty')}</th>
                      <th scope="col" className={`${th} text-left`}>{t('detail.account')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {data.lines.map((l) => (
                      <tr key={l.lineNo} className="border-t border-border align-top">
                        <td className="px-2 py-1.5"><span className="font-medium">{l.sourceCode}</span>
                          {l.sourceName && <span className="block text-xs text-muted-foreground">{l.sourceName}</span>}</td>
                        <td className="num px-2 py-1.5 text-right">{Number(l.debit) ? localAmt(l.debit) : ''}</td>
                        <td className="num px-2 py-1.5 text-right">{Number(l.credit) ? localAmt(l.credit) : ''}</td>
                        <td className="px-2 py-1.5">{l.counterpartyCode ?? ''}</td>
                        <td className="px-2 py-1.5">{l.accountId ? `${l.accountNumber} ${l.accountName}` : <span className="text-warning-text">{t('detail.unmapped')}</span>}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </ScrollRegion>
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onMap}><Link2 aria-hidden />{t('balances.map')}</Button>
          <Button onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
