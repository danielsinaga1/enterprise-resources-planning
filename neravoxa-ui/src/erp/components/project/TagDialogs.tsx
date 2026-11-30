/**
 * Dialog penandaan baris jurnal ke proyek:
 *  - AssignLinesDialog: cari baris pendapatan/beban yang belum bertanda (teks, rentang tanggal, jenis), pilih, lalu tandai
 *    ke proyek + aktivitas (+ kategori biaya; kosong = aturan akun).
 *  - RetagDialog: ubah aktivitas/kategori baris yang sudah bertanda.
 */
import { useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Search } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { formatDate, formatRupiah } from '@/lib/format';
import { useDebounce } from '@/hooks/useDebounce';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { DateInput, Field, LoadingState } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader, ScrollRegion } from '@/components/sales/dialog-parts-b';
import { dialogShellClass } from '@/components/sales/dialog-classes-b';
import { CATEGORIES, PRJ_BASE, PRJ_KEY, errorMessage, n, type LedgerResponse, type ProjectDetail } from './common';

const NONE = '__none__';
const AUTO = '__auto__';
const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

function TagFields({ project, activityId, category, onActivity, onCategory, showCategory = true }: {
  project: ProjectDetail; activityId: string; category: string; onActivity: (v: string) => void; onCategory: (v: string) => void; showCategory?: boolean;
}) {
  const { t } = useTranslation('project');
  return (
    <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
      <Field label={t('tag.activity')}>
        {(control) => (
          <Select value={activityId || NONE} onValueChange={(v) => onActivity(v === NONE ? '' : v)}>
            <SelectTrigger {...control}><SelectValue /></SelectTrigger>
            <SelectContent>
              <SelectItem value={NONE}>{t('tag.noActivity')}</SelectItem>
              {project.activities.map((a) => <SelectItem key={a.id} value={a.id}>{a.code}. {a.name}</SelectItem>)}
            </SelectContent>
          </Select>
        )}
      </Field>
      {showCategory && (
        <Field label={t('tag.category')} hint={t('tag.categoryHint')}>
          {(control) => (
            <Select value={category || AUTO} onValueChange={(v) => onCategory(v === AUTO ? '' : v)}>
              <SelectTrigger {...control}><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectItem value={AUTO}>{t('tag.autoCategory')}</SelectItem>
                {CATEGORIES.map((c) => <SelectItem key={c} value={c}>{t(`category.${c}`)}</SelectItem>)}
              </SelectContent>
            </Select>
          )}
        </Field>
      )}
    </div>
  );
}

function useAssign(project: ProjectDetail, onDone: () => void, setError: (s: string) => void) {
  const { t } = useTranslation('project');
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (body: { lineIds: string[]; projectId: string | null; activityId?: string | null; category?: string | null }) =>
      (await api.post<{ updated: number }>(`${PRJ_BASE}/lines/assign`, body)).data,
    onSuccess: (d, body) => {
      toast.success(body.projectId ? t('tag.tagged', { count: d.updated, number: project.projectNumber }) : t('tag.untagged', { count: d.updated }));
      queryClient.invalidateQueries({ queryKey: [PRJ_KEY] });
      onDone();
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
}

export function AssignLinesDialog({ project, onClose }: { project: ProjectDetail; onClose: () => void }) {
  const { t } = useTranslation('project');
  const [q, setQ] = useState('');
  const [range, setRange] = useState({ startDate: project.startDate, endDate: '' });
  const [rootType, setRootType] = useState<'EXPENSE' | 'REVENUE' | ''>('');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [activityId, setActivityId] = useState('');
  const [category, setCategory] = useState('');
  const [error, setError] = useState('');
  const search = useDebounce(q.trim(), 300);
  const query = useQuery({
    queryKey: [PRJ_KEY, 'untagged', search, range, rootType],
    queryFn: async () => (await api.get<LedgerResponse>(`${PRJ_BASE}/lines`, { params: {
      status: 'untagged', search: search || undefined, startDate: range.startDate || undefined, endDate: range.endDate || undefined,
      rootType: rootType || undefined, limit: 100,
    } })).data,
    placeholderData: keepPreviousData,
  });
  const rows = query.data?.data ?? [];
  const assign = useAssign(project, onClose, setError);
  const allOnPage = rows.length > 0 && rows.every((r) => selected.has(r.id));
  const toggle = (id: string, on: boolean) => setSelected((prev) => {
    const next = new Set(prev);
    if (on) next.add(id); else next.delete(id);
    return next;
  });
  const selectedRows = rows.filter((r) => selected.has(r.id));
  const sum = selectedRows.reduce((s, r) => s + (r.rootType === 'REVENUE' ? 0 : n(r.amount)), 0);

  return (
    <Dialog open onOpenChange={(o) => !o && !assign.isPending && onClose()}>
      <DialogContent size="doc" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('tag.assignTitle', { number: project.projectNumber })}</DialogTitle>
          <DialogDescription>{t('tag.assignDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3 [&>*]:min-w-0">
          <div className="grid min-w-0 grid-cols-2 items-end gap-3 sm:grid-cols-[minmax(0,1fr)_10rem_10rem_10rem]">
            <Field label={t('tag.search')} className="col-span-2 sm:col-span-1">
              {(control) => (
                <div className="relative">
                  <Search className="pointer-events-none absolute left-2.5 top-1/2 size-4 -translate-y-1/2 text-muted-foreground" aria-hidden />
                  <Input {...control} className="pl-8" value={q} onChange={(e) => setQ(e.target.value)} placeholder={t('tag.searchPlaceholder')} />
                </div>
              )}
            </Field>
            <Field label={t('tag.from')}><DateInput value={range.startDate} onChange={(v) => setRange({ ...range, startDate: v })} /></Field>
            <Field label={t('tag.to')}><DateInput value={range.endDate} onChange={(v) => setRange({ ...range, endDate: v })} /></Field>
            <Field label={t('tag.type')} className="col-span-2 sm:col-span-1">
              {(control) => (
                <Select value={rootType || 'ALL'} onValueChange={(v) => setRootType(v === 'ALL' ? '' : (v as 'EXPENSE' | 'REVENUE'))}>
                  <SelectTrigger {...control}><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="ALL">{t('tag.allTypes')}</SelectItem>
                    <SelectItem value="EXPENSE">{t('costs.cost')}</SelectItem>
                    <SelectItem value="REVENUE">{t('costs.revenue')}</SelectItem>
                  </SelectContent>
                </Select>
              )}
            </Field>
          </div>
          {query.isLoading ? <LoadingState label={t('common.loading')} /> : rows.length === 0 ? (
            <p className="rounded-md border border-dashed border-border p-6 text-center text-sm text-muted-foreground">{t('tag.noLines')}</p>
          ) : (
            <ScrollRegion label={t('tag.linesLabel')} className="relative max-h-[45vh] border border-border">
              <table className="w-full min-w-[44rem] text-sm">
                <thead className="sticky top-0 z-[1] bg-muted">
                  <tr>
                    <th scope="col" className={`${th} w-10`}>
                      <Checkbox aria-label={t('tag.selectAll')} checked={allOnPage}
                        onCheckedChange={(c) => setSelected(c === true ? new Set(rows.map((r) => r.id)) : new Set())} />
                    </th>
                    <th scope="col" className={`${th} text-left`}>{t('costs.journal')}</th>
                    <th scope="col" className={`${th} text-left`}>{t('costs.account')}</th>
                    <th scope="col" className={`${th} text-right`}>{t('costs.amount')}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((r) => (
                    <tr key={r.id} className={cn('border-t border-border align-top', selected.has(r.id) && 'bg-primary-subtle/30')}>
                      <td className="px-2 py-1.5">
                        <Checkbox aria-label={t('tag.selectLine', { entry: r.entryNumber, account: r.accountName })} checked={selected.has(r.id)}
                          onCheckedChange={(c) => toggle(r.id, c === true)} />
                      </td>
                      <td className="px-2 py-1.5">
                        <span className="block font-mono text-xs">{r.entryNumber}</span>
                        <span className="block text-xs text-muted-foreground">{formatDate(r.date)} · {r.description || r.narration || '—'}</span>
                      </td>
                      <td className="px-2 py-1.5 text-xs">{r.accountNumber} · {r.accountName}</td>
                      <td className="num px-2 py-1.5 text-right">
                        {formatRupiah(r.amount)}
                        <span className="block text-xs text-muted-foreground">{r.rootType === 'REVENUE' ? t('costs.revenue') : t('costs.cost')}</span>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </ScrollRegion>
          )}
          {(query.data?.total ?? 0) > rows.length && <p className="text-xs text-muted-foreground">{t('tag.moreLines', { shown: rows.length, total: query.data?.total })}</p>}
          <TagFields project={project} activityId={activityId} category={category} onActivity={setActivityId} onCategory={setCategory} />
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <p className="mr-auto text-sm text-muted-foreground" aria-live="polite">
            {t('tag.selected', { count: selected.size })}{sum !== 0 && ` · ${t('tag.selectedCost', { amount: formatRupiah(sum) })}`}
          </p>
          <Button variant="outline" onClick={onClose} disabled={assign.isPending}>{t('common.cancel')}</Button>
          <Button disabled={selected.size === 0 || assign.isPending}
            onClick={() => { setError(''); assign.mutate({ lineIds: [...selected], projectId: project.id, activityId: activityId || null, category: category || null }); }}>
            {assign.isPending ? t('common.saving') : t('tag.assign', { count: selected.size })}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

export function RetagDialog({ project, lineIds, hasCost, onClose }: { project: ProjectDetail; lineIds: string[]; hasCost: boolean; onClose: () => void }) {
  const { t } = useTranslation('project');
  const [activityId, setActivityId] = useState('');
  const [category, setCategory] = useState('');
  const [error, setError] = useState('');
  const assign = useAssign(project, onClose, setError);
  return (
    <Dialog open onOpenChange={(o) => !o && !assign.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('tag.retagTitle', { count: lineIds.length })}</DialogTitle>
          <DialogDescription>{t('tag.retagDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <TagFields project={project} activityId={activityId} category={category} onActivity={setActivityId} onCategory={setCategory} showCategory={hasCost} />
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={assign.isPending}>{t('common.cancel')}</Button>
          <Button disabled={assign.isPending}
            onClick={() => { setError(''); assign.mutate({ lineIds, projectId: project.id, activityId: activityId || null, category: category || null }); }}>
            {assign.isPending ? t('common.saving') : t('common.save')}
          </Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

export function useUntag(project: ProjectDetail, onDone: () => void) {
  const { t } = useTranslation('project');
  const [, setError] = useState('');
  const m = useAssign(project, onDone, setError);
  return {
    pending: m.isPending,
    run: async (lineIds: string[]) => {
      try {
        await m.mutateAsync({ lineIds, projectId: null });
      } catch (err) {
        toast.error(errorMessage(err, t('common.failed')), { duration: 10_000 });
        throw err;
      }
    },
  };
}
