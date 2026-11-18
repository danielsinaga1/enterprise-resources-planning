/** Routing BOM: urutan operasi per pusat kerja dengan waktu setup & proses; biaya konversi standar per batch hasil. */
import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatNumber, formatRupiah } from '@/lib/format';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import type { Paginated } from '@/components/shared';
import { ComboboxField } from '../overlays/ComboboxField';
import { FormError, ScrollRegion } from '../sales/dialog-parts-b';
import { BOM_BASE, type BomRow } from '../manufacturing/common';
import { RT_BASE, errorMessage, hours, num, useWorkCenters, type BomRouting } from './common';

const th = 'px-2 py-1.5 text-xs font-medium text-muted-foreground';
interface Row { key: string; opNo: string; name: string; workCenterId: string; setupMinutes: string; runMinutes: string; notes: string }

let seq = 0;
const blank = (opNo: number): Row => ({ key: `n${seq++}`, opNo: String(opNo), name: '', workCenterId: '', setupMinutes: '0', runMinutes: '0', notes: '' });

export default function RoutingTab({ canEdit, bomId, onBomChange }: { canEdit: boolean; bomId: string | null; onBomChange: (id: string | null) => void }) {
  const { t } = useTranslation('routing');
  const queryClient = useQueryClient();
  const [search, setSearch] = useState('');
  const { data: boms } = useQuery({
    queryKey: ['routing', 'bom-search', search],
    queryFn: async () => (await api.get<Paginated<BomRow>>(BOM_BASE, { params: { search: search || undefined, limit: 50 } })).data,
  });
  const { data: centers } = useWorkCenters(true);
  const { data: routing } = useQuery({
    queryKey: ['routing', 'bom', bomId],
    queryFn: async () => (await api.get<BomRouting>(`${RT_BASE}/boms/${bomId}`)).data,
    enabled: !!bomId,
  });
  const [rows, setRows] = useState<Row[]>([]);
  const [error, setError] = useState('');
  useEffect(() => {
    if (!routing) return;
    setRows(routing.operations.map((o) => ({ key: o.id, opNo: String(o.opNo), name: o.name, workCenterId: o.workCenterId,
      setupMinutes: String(o.setupMinutes ?? 0), runMinutes: String(o.runMinutes ?? 0), notes: o.notes ?? '' })));
    setError('');
  }, [routing]);
  const save = useMutation({
    mutationFn: async () => (await api.put<BomRouting>(`${RT_BASE}/boms/${bomId}`, {
      operations: rows.map((r) => ({ opNo: Number(r.opNo), name: r.name, workCenterId: r.workCenterId, setupMinutes: Number(r.setupMinutes || 0),
        runMinutes: Number(r.runMinutes || 0), notes: r.notes || null })),
    })).data,
    onSuccess: (d) => {
      toast.success(d.draftOrders > 0 ? t('routing.savedDrafts', { count: d.draftOrders }) : t('routing.saved'));
      queryClient.setQueryData(['routing', 'bom', bomId], d);
      queryClient.invalidateQueries({ queryKey: ['routing', 'work-centers'] });
      queryClient.invalidateQueries({ queryKey: ['manufacturing'] });
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const set = (key: string, patch: Partial<Row>) => setRows((rs) => rs.map((r) => (r.key === key ? { ...r, ...patch } : r)));
  const output = num(routing?.outputQty);
  const rateOf = (wcId: string) => num(centers?.find((c) => c.id === wcId)?.hourlyCost);
  const batch = rows.reduce((acc, r) => {
    const h = (num(r.setupMinutes) + num(r.runMinutes) * output) / 60;
    return { hours: acc.hours + h, cost: acc.cost + h * rateOf(r.workCenterId) };
  }, { hours: 0, cost: 0 });
  return (
    <div className="space-y-4">
      <p className="max-w-3xl text-sm text-muted-foreground">{t('routing.hint')}</p>
      <div className="max-w-xl">
        <ComboboxField label={t('routing.bom')} value={bomId ?? ''} onChange={(v) => onBomChange(v || null)} onSearchChange={setSearch}
          options={(boms?.data ?? []).map((b) => ({ value: b.id, label: `${b.bomNumber} · ${b.itemName} v${b.version}` }))}
          placeholder={t('routing.bomPlaceholder')} />
      </div>
      {routing && (
        <section aria-labelledby="routing-ops" className="space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 id="routing-ops" className="text-base font-semibold">{t('routing.title', { bom: routing.bomNumber, item: routing.itemName, version: routing.version })}</h2>
            <p className="text-sm text-muted-foreground">{t('routing.batch', { qty: formatNumber(output, { maxDecimals: 3 }), unit: routing.unit,
              hours: hours(batch.hours), cost: formatRupiah(batch.cost), unitCost: formatRupiah(output > 0 ? batch.cost / output : 0) })}</p>
          </div>
          <ScrollRegion label={t('routing.tableLabel')} className="relative rounded-md border border-border">
            <table className="w-full min-w-[860px] text-sm">
              <thead className="bg-muted/50">
                <tr>
                  <th className={`${th} w-20 text-left`}>{t('routing.cols.opNo')}</th>
                  <th className={`${th} text-left`}>{t('routing.cols.name')}</th>
                  <th className={`${th} w-56 text-left`}>{t('routing.cols.wc')}</th>
                  <th className={`${th} w-28 text-right`}>{t('routing.cols.setup')}</th>
                  <th className={`${th} w-32 text-right`}>{t('routing.cols.run', { unit: routing.unit })}</th>
                  <th className={`${th} w-28 text-right`}>{t('routing.cols.batch')}</th>
                  <th className={th}><span className="sr-only">{t('common.actions')}</span></th>
                </tr>
              </thead>
              <tbody>
                {rows.map((r) => {
                  const h = (num(r.setupMinutes) + num(r.runMinutes) * output) / 60;
                  return (
                    <tr key={r.key} className="border-t border-border">
                      <td className="px-1 py-1"><NumberInput aria-label={t('routing.cols.opNo')} min={1} step={1} value={r.opNo} disabled={!canEdit}
                        onChange={(e) => set(r.key, { opNo: e.target.value })} /></td>
                      <td className="px-1 py-1"><Input aria-label={t('routing.nameFor', { no: r.opNo })} value={r.name} maxLength={80} disabled={!canEdit}
                        onChange={(e) => set(r.key, { name: e.target.value })} /></td>
                      <td className="px-1 py-1">
                        <Select value={r.workCenterId} onValueChange={(v) => set(r.key, { workCenterId: v })} disabled={!canEdit}>
                          <SelectTrigger aria-label={t('routing.wcFor', { no: r.opNo })}><SelectValue placeholder={t('routing.pickWc')} /></SelectTrigger>
                          <SelectContent>{(centers ?? []).map((c) => <SelectItem key={c.id} value={c.id}>{c.code} · {c.name}</SelectItem>)}</SelectContent>
                        </Select>
                      </td>
                      <td className="px-1 py-1"><NumberInput aria-label={t('routing.setupFor', { no: r.opNo })} min={0} step="any" value={r.setupMinutes}
                        disabled={!canEdit} onChange={(e) => set(r.key, { setupMinutes: e.target.value })} /></td>
                      <td className="px-1 py-1"><NumberInput aria-label={t('routing.runFor', { no: r.opNo })} min={0} step="any" value={r.runMinutes}
                        disabled={!canEdit} onChange={(e) => set(r.key, { runMinutes: e.target.value })} /></td>
                      <td className="num px-2 py-1 text-right">{t('routing.hoursValue', { hours: hours(h) })}</td>
                      <td className="px-1 py-1 text-right">
                        {canEdit && <Button variant="ghost" size="icon-sm" aria-label={t('routing.removeFor', { no: r.opNo })}
                          onClick={() => setRows((rs) => rs.filter((x) => x.key !== r.key))}><Trash2 aria-hidden /></Button>}
                      </td>
                    </tr>
                  );
                })}
                {rows.length === 0 && <tr><td colSpan={7} className="px-2 py-6 text-center text-muted-foreground">{t('routing.empty')}</td></tr>}
              </tbody>
            </table>
          </ScrollRegion>
          <FormError message={error} />
          {canEdit && (
            <div className="flex flex-wrap gap-2">
              <Button variant="outline" onClick={() => setRows((rs) => [...rs, blank((Math.max(0, ...rs.map((x) => num(x.opNo))) || 0) + 10)])}>
                <Plus aria-hidden />{t('routing.addOp')}
              </Button>
              <Button onClick={() => save.mutate()} disabled={save.isPending || rows.some((r) => !r.name.trim() || !r.workCenterId)}>{t('routing.save')}</Button>
            </div>
          )}
          {(centers?.length ?? 0) === 0 && <p className="text-sm text-warning-text">{t('routing.noCenters')}</p>}
        </section>
      )}
    </div>
  );
}
