/** Daftar BOM per produk & versi, detail (bahan, produk samping, proses, estimasi biaya), salin versi, default, hapus. */
import { useMemo, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Copy, ListTree, Pencil, Plus, Star, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { cn } from '@/lib/utils';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ConfirmDialog, DataTable, DocumentLink, Field, FilterBar, StatusBadge, listTableProps, type Paginated } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import BomModal from './BomModal';
import { BOM_BASE, errorMessage, money, num, qty, type BomDetail, type BomRow } from './common';

const FILTERS = ['active'] as const;

export default function BomsTab({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation('manufacturing');
  const list = useListState({ filters: FILTERS });
  const [openId, setOpenId] = useState<string | null>(null);
  const [editing, setEditing] = useState<{ open: boolean; bom: BomDetail | null }>({ open: false, bom: null });
  const query = useQuery({
    queryKey: ['manufacturing', 'boms', list.params],
    queryFn: async () => (await api.get<Paginated<BomRow>>(BOM_BASE, { params: list.params })).data,
    placeholderData: keepPreviousData,
  });

  const columns = useMemo<ColumnDef<BomRow>[]>(
    () => [
      {
        id: 'product',
        header: t('bom.cols.product'),
        cell: ({ row }) => (
          <div className="flex min-w-0 flex-col items-start gap-0.5">
            <DocumentLink className="font-sans text-sm" onClick={() => setOpenId(row.original.id)}>{row.original.itemName}</DocumentLink>
            <span className="text-xs text-muted-foreground">{row.original.itemCode} · {row.original.bomNumber}</span>
          </div>
        ),
      },
      {
        id: 'version',
        header: t('bom.cols.version'),
        cell: ({ row }) => (
          <span className="inline-flex flex-wrap items-center gap-1.5">
            <span className="font-medium">v{row.original.version}</span>
            {row.original.isDefault && <StatusBadge status="default" label={t('bom.defaultBadge')} tone="primary" />}
            {!row.original.isActive && <StatusBadge status="Inactive" label={t('bom.inactive')} tone="neutral" />}
          </span>
        ),
      },
      { id: 'name', header: t('bom.cols.name'), meta: { hideBelow: 'md' }, cell: ({ row }) => row.original.name ?? '—' },
      { id: 'output', header: t('bom.cols.output'), meta: { align: 'right', hideBelow: 'sm' },
        cell: ({ row }) => <span className="num">{qty(row.original.outputQty)} {row.original.unit}</span> },
      { id: 'lines', header: t('bom.cols.lines'), meta: { hideBelow: 'md' },
        cell: ({ row }) => t('bom.linesSummary', { inputs: row.original.inputCount, byProducts: row.original.byProductCount }) },
      { id: 'cost', header: t('bom.cols.unitCost'), meta: { align: 'right' },
        cell: ({ row }) => <span className="num">{money(row.original.unitCost)}<span className="text-xs text-muted-foreground">/{row.original.unit}</span></span> },
    ],
    [t],
  );

  return (
    <div className="space-y-3">
      <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t('bom.searchPlaceholder')}
        actions={canEdit ? <Button onClick={() => setEditing({ open: true, bom: null })}><Plus aria-hidden />{t('bom.create')}</Button> : undefined}>
        <label className="flex items-center gap-2 text-sm">
          <Switch checked={list.filters.active === 'true'} onCheckedChange={(v: boolean) => list.setFilter('active', v ? 'true' : '')} />
          {t('bom.activeOnly')}
        </label>
      </FilterBar>
      <DataTable
        {...listTableProps(list, query.data?.total)}
        label={t('bom.tableLabel')}
        itemLabel={t('bom.itemLabel')}
        columns={columns}
        data={query.data?.data}
        getRowId={(r) => r.id}
        loading={query.isLoading}
        fetching={query.isFetching && query.isPlaceholderData}
        error={query.error}
        onRetry={() => query.refetch()}
        onRowClick={(r) => setOpenId(r.id)}
        rowClassName={(r) => (r.isActive ? undefined : 'text-muted-foreground')}
        empty={{
          title: t('bom.empty.title'),
          description: t('bom.empty.description'),
          action: canEdit ? <Button size="sm" onClick={() => setEditing({ open: true, bom: null })}><Plus aria-hidden />{t('bom.create')}</Button> : undefined,
        }}
      />
      {openId && (
        <BomDetailDialog id={openId} canEdit={canEdit} onClose={() => setOpenId(null)}
          onEdit={(b) => { setOpenId(null); setEditing({ open: true, bom: b }); }} onOpen={setOpenId} />
      )}
      {editing.open && (
        <BomModal bom={editing.bom} onClose={() => setEditing({ open: false, bom: null })}
          onSaved={(b) => { setEditing({ open: false, bom: null }); setOpenId(b.id); }} />
      )}
    </div>
  );
}

function BomDetailDialog({ id, canEdit, onClose, onEdit, onOpen }: {
  id: string;
  canEdit: boolean;
  onClose: () => void;
  onEdit: (b: BomDetail) => void;
  onOpen: (id: string) => void;
}) {
  const { t } = useTranslation('manufacturing');
  const queryClient = useQueryClient();
  const { data: b, isLoading, error } = useQuery({
    queryKey: ['manufacturing', 'bom', id],
    queryFn: async () => (await api.get<BomDetail>(`${BOM_BASE}/${id}`)).data,
  });
  const [copyOpen, setCopyOpen] = useState(false);
  const [version, setVersion] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [actionError, setActionError] = useState('');
  const [treeOpen, setTreeOpen] = useState(false);
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
  const copy = useMutation({
    mutationFn: async () => (await api.post<BomDetail>(`${BOM_BASE}/${id}/copy`, { version })).data,
    onSuccess: (d) => { toast.success(t('bom.copied', { version: d.version })); refresh(); setCopyOpen(false); onOpen(d.id); },
    onError: (err) => setActionError(errorMessage(err, t('common.failed'))),
  });
  const makeDefault = useMutation({
    mutationFn: async () => (await api.post<BomDetail>(`${BOM_BASE}/${id}/default`)).data,
    onSuccess: () => { toast.success(t('bom.defaultSet')); refresh(); },
    onError: (err) => toast.error(errorMessage(err, t('common.failed'))),
  });
  const remove = useMutation({
    mutationFn: async () => api.delete(`${BOM_BASE}/${id}`),
    onSuccess: () => { toast.success(t('bom.deleted')); refresh(); onClose(); },
    onError: (err) => { toast.error(errorMessage(err, t('common.failed'))); setConfirmDelete(false); },
  });
  const inputs = b?.lines.filter((l) => l.lineType === 'Input') ?? [];
  const byProducts = b?.lines.filter((l) => l.lineType === 'ByProduct') ?? [];
  const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent size="lg" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{b ? `${b.itemName} · v${b.version}` : t('common.loading')}</DialogTitle>
          <DialogDescription>{b ? `${b.bomNumber}${b.name ? ` · ${b.name}` : ''} · ${t('bom.perOutput', { qty: qty(b.outputQty), unit: b.unit })}` : ''}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-4">
          {isLoading && <p className="text-sm text-muted-foreground">{t('common.loading')}</p>}
          {error && <FormError message={errorMessage(error, t('common.failed'))} />}
          {b && (
            <>
              <div className="flex flex-wrap items-center gap-1.5">
                {b.isDefault && <StatusBadge status="default" label={t('bom.defaultBadge')} tone="primary" />}
                <StatusBadge status={b.isActive ? 'Active' : 'Inactive'} label={b.isActive ? t('bom.active') : t('bom.inactive')} tone={b.isActive ? 'success' : 'neutral'} />
                {b.orderCount > 0 && <span className="text-xs text-muted-foreground">{t('bom.usedBy', { count: b.orderCount })}</span>}
              </div>
              <section>
                <h3 className="mb-1.5 text-sm font-medium">{t('bom.inputs')}</h3>
                <div className="overflow-x-auto rounded-md border border-border">
                  <table className="w-full text-sm">
                    <thead className="bg-muted/50">
                      <tr>
                        <th className={`${th} text-left`}>{t('bom.item')}</th>
                        <th className={`${th} text-right`}>{t('bom.cols.qty')}</th>
                        <th className={`${th} text-right`}>{t('bom.scrapPct')}</th>
                        <th className={`${th} text-right`}>{t('bom.cols.avgCost')}</th>
                        <th className={`${th} text-right`}>{t('bom.cols.value')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {inputs.map((l) => (
                        <tr key={l.id} className="border-t border-border">
                          <td className="px-2 py-1.5">{l.itemName}<span className="block text-xs text-muted-foreground">{l.itemCode}{l.itemActive ? '' : ` · ${t('bom.itemInactive')}`}</span></td>
                          <td className="num px-2 py-1.5 text-right">{qty(l.quantity)} {l.unit}</td>
                          <td className="num px-2 py-1.5 text-right">{num(l.scrapPct) ? `${qty(l.scrapPct)}%` : '—'}</td>
                          <td className="num px-2 py-1.5 text-right">{money(l.averageCost)}</td>
                          <td className="num px-2 py-1.5 text-right">{money(l.lineValue)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </section>
              {byProducts.length > 0 && (
                <section>
                  <h3 className="mb-1.5 text-sm font-medium">{t('bom.byProducts')}</h3>
                  <div className="overflow-x-auto rounded-md border border-border">
                    <table className="w-full text-sm">
                      <tbody>
                        {byProducts.map((l) => (
                          <tr key={l.id} className="border-t border-border first:border-t-0">
                            <td className="px-2 py-1.5">{l.itemName}<span className="block text-xs text-muted-foreground">{l.itemCode}</span></td>
                            <td className="num px-2 py-1.5 text-right">{qty(l.quantity)} {l.unit}</td>
                            <td className="num px-2 py-1.5 text-right">{t('bom.nrvEach', { value: money(l.unitValue) })}</td>
                            <td className="num px-2 py-1.5 text-right">−{money(l.lineValue)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </section>
              )}
              {b.processes.length > 0 && (
                <p className="text-sm"><span className="text-muted-foreground">{t('bom.processes')}:</span> {b.processes.map((p) => p.name).join(' → ')}</p>
              )}
              <dl className="grid grid-cols-2 gap-3 rounded-md border border-border p-3 text-sm sm:grid-cols-4">
                <div><dt className="text-xs text-muted-foreground">{t('bom.costMaterial')}</dt><dd className="num">{money(b.cost.materialCost)}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('bom.costByProduct')}</dt><dd className="num">−{money(b.cost.byProductValue)}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('bom.costNet')}</dt><dd className="num">{money(b.cost.netCost)}</dd></div>
                <div><dt className="text-xs text-muted-foreground">{t('bom.costUnit', { unit: b.unit })}</dt><dd className="num font-semibold">{money(b.cost.unitCost)}</dd></div>
              </dl>
              <p className="text-xs text-muted-foreground">{t('bom.costHint')}</p>
              {b.notes && <p className="text-sm"><span className="text-muted-foreground">{t('common.notes')}:</span> {b.notes}</p>}
              {treeOpen ? <ExplodeView bomId={b.id} defaultQty={num(b.outputQty)} unit={b.unit} /> : (
                <Button variant="outline" size="sm" className="self-start" onClick={() => setTreeOpen(true)}><ListTree aria-hidden />{t('bom.tree.open')}</Button>
              )}
              {copyOpen && (
                <div className="flex flex-wrap items-end gap-2 rounded-md border border-border p-3">
                  <Field label={t('bom.newVersion')} className="w-48"><Input value={version} onChange={(e) => setVersion(e.target.value)} autoFocus /></Field>
                  <Button onClick={() => copy.mutate()} disabled={!version.trim() || copy.isPending}>{t('bom.copy')}</Button>
                  <Button variant="ghost" onClick={() => setCopyOpen(false)}>{t('common.cancel')}</Button>
                </div>
              )}
              <FormError message={actionError} />
            </>
          )}
        </OverlayBody>
        <OverlayFooter>
          {b && canEdit && (
            <div className="mr-auto flex flex-wrap gap-2">
              <Button variant="outline" onClick={() => onEdit(b)}><Pencil aria-hidden />{t('bom.edit')}</Button>
              <Button variant="outline" onClick={() => { setVersion(''); setCopyOpen(true); }}><Copy aria-hidden />{t('bom.copy')}</Button>
              {!b.isDefault && b.isActive && (
                <Button variant="outline" disabled={makeDefault.isPending} onClick={() => makeDefault.mutate()}><Star aria-hidden />{t('bom.makeDefault')}</Button>
              )}
              {b.orderCount === 0 && (
                <Button variant="outline" onClick={() => setConfirmDelete(true)}><Trash2 aria-hidden />{t('bom.delete')}</Button>
              )}
            </div>
          )}
          <Button variant="outline" onClick={onClose}>{t('common.close')}</Button>
        </OverlayFooter>
        <ConfirmDialog open={confirmDelete} onOpenChange={setConfirmDelete} tone="danger" title={t('bom.deleteConfirm', { number: b?.bomNumber ?? '' })}
          confirmLabel={t('bom.delete')} loading={remove.isPending} onConfirm={() => { remove.mutate(); }} />
      </DialogContent>
    </Dialog>
  );
}

interface ExplodeResult {
  bomLabel: string;
  unit: string;
  quantity: string | number;
  rows: Array<{ level: number; itemId: string; itemCode: string | null; itemName: string; unit: string | null; quantity: string | number;
    onHand: string | number | null; manufactured: boolean; bomLabel: string | null }>;
  materials: Array<{ itemId: string; itemCode: string | null; itemName: string; unit: string | null; quantity: string | number;
    onHand: string | number | null; value: string | number }>;
  materialCost: string | number;
  unitCost: string | number;
  warnings: string[];
}

/** Struktur BOM bertingkat untuk kuantitas hasil tertentu: pohon komponen dan rekap bahan dasar beserta biayanya. */
function ExplodeView({ bomId, defaultQty, unit }: { bomId: string; defaultQty: number; unit: string }) {
  const { t } = useTranslation('manufacturing');
  const [q, setQ] = useState(String(defaultQty));
  const quantity = Number(q) > 0 ? Number(q) : defaultQty;
  const { data, isFetching } = useQuery({
    queryKey: ['manufacturing', 'bom-explode', bomId, quantity],
    queryFn: async () => (await api.get<ExplodeResult>(`${BOM_BASE}/${bomId}/explode`, { params: { qty: quantity } })).data,
  });
  return (
    <section className="space-y-2 rounded-md border border-border p-3">
      <div className="flex flex-wrap items-end justify-between gap-2">
        <h3 className="text-sm font-medium">{t('bom.tree.title')}</h3>
        <Field label={t('bom.tree.quantity', { unit })} className="w-44">
          <NumberInput min={0} step="any" value={q} onChange={(e) => setQ(e.target.value)} />
        </Field>
      </div>
      {data?.warnings.map((w) => <p key={w} className="text-xs text-warning-text">{w}</p>)}
      <ul className={cn('space-y-0.5 text-sm', isFetching && 'opacity-60')}>
        {(data?.rows ?? []).map((r, i) => (
          <li key={`${r.itemId}-${i}`} className="flex justify-between gap-2" style={{ paddingLeft: `${(r.level - 1) * 16}px` }}>
            <span className="min-w-0 truncate">
              {r.level > 1 ? '└ ' : ''}{r.itemName}
              {r.manufactured && <span className="ml-1 text-xs text-muted-foreground">({r.bomLabel})</span>}
            </span>
            <span className="num shrink-0">{qty(r.quantity)} {r.unit ?? ''}</span>
          </li>
        ))}
      </ul>
      {data && (
        <>
          <p className="pt-1 text-xs font-medium text-muted-foreground">{t('bom.tree.materials')}</p>
          <ul className="space-y-0.5 text-sm">
            {data.materials.map((m) => (
              <li key={m.itemId} className="flex justify-between gap-2">
                <span className="min-w-0 truncate">{m.itemName} <span className="text-xs text-muted-foreground">{t('bom.tree.onHand', { qty: qty(m.onHand) })}</span></span>
                <span className="num shrink-0">{qty(m.quantity)} {m.unit ?? ''} · {money(m.value)}</span>
              </li>
            ))}
          </ul>
          <p className="text-sm">{t('bom.tree.cost', { total: money(data.materialCost), unit, each: money(data.unitCost) })}</p>
        </>
      )}
    </section>
  );
}
