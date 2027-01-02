/** Cetak label QR untuk barang, rak, lot, dan nomor seri: isi jumlah per baris, pilih ukuran, cetak. */
import { useEffect, useMemo, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { useTranslation } from 'react-i18next';
import { Printer } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { formatDate } from '@/lib/format';
import { useListState } from '@/hooks/useListState';
import { Button } from '@/components/ui/button';
import { NumberInput } from '@/components/ui/number-input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { DataTable, FilterBar, listTableProps, type Paginated } from '@/components/shared';
import { BC_BASE, LABEL_TYPES, type LabelRow, type LabelType } from './common';
import { LABEL_SIZES, MAX_LABELS, labelsHtml, printHtml, type PrintLabel } from './labels';

const FILTERS = ['type'] as const;
const SIZE_KEY = 'erp_label_size';

export default function LabelsTab() {
  const { t } = useTranslation('barcode');
  const list = useListState({ filters: FILTERS });
  const type: LabelType = LABEL_TYPES.find((x) => x === list.filters.type) ?? 'item';
  const [chosen, setChosen] = useState<Record<string, PrintLabel>>({});
  const [sizeId, setSizeId] = useState(() => localStorage.getItem(SIZE_KEY) ?? LABEL_SIZES[0].id);
  const [printing, setPrinting] = useState(false);
  const [preview, setPreview] = useState('');
  const size = LABEL_SIZES.find((s) => s.id === sizeId) ?? LABEL_SIZES[0];
  const query = useQuery({
    queryKey: ['barcodes', 'labels', { ...list.params, type }],
    queryFn: async () => (await api.get<Paginated<LabelRow>>(`${BC_BASE}/labels`, { params: { ...list.params, type } })).data,
    placeholderData: keepPreviousData,
  });
  const labels = Object.values(chosen).filter((l) => l.copies > 0);
  const total = labels.reduce((s, l) => s + l.copies, 0);
  const sample = labels[0]?.row ?? query.data?.data[0];

  useEffect(() => {
    let alive = true;
    if (!sample) {
      setPreview('');
      return undefined;
    }
    // Pratinjau satu label, selalu tanpa tata letak lembar A4.
    void labelsHtml([{ row: sample, copies: 1 }], { ...size, sheet: undefined }, (d) => t('fields.expires', { date: formatDate(d) }))
      .then((html) => { if (alive) setPreview(html); });
    return () => {
      alive = false;
    };
  }, [sample, size, t]);

  const columns = useMemo<ColumnDef<LabelRow>[]>(() => [
    {
      id: 'title', header: t(`types.${type}`),
      cell: ({ row }) => <div className="min-w-0"><span className="break-words font-medium">{row.original.title}</span>
        <span className="block text-xs text-muted-foreground">{row.original.subtitle}</span></div>,
    },
    {
      id: 'detail', header: t('labels.detail'), meta: { hideBelow: 'sm' },
      cell: ({ row }) => [row.original.detail, row.original.expiryDate ? t('fields.expires', { date: formatDate(row.original.expiryDate) }) : null].filter(Boolean).join(' · ') || '—',
    },
    {
      id: 'copies', header: t('labels.copies'), meta: { align: 'right', headerClassName: 'w-28', cellClassName: 'w-28' },
      cell: ({ row }) => (
        <NumberInput className="num text-right" min={0} max={MAX_LABELS} step={1} inputMode="numeric" placeholder="0" aria-label={t('labels.copiesFor', { name: row.original.title })}
          value={chosen[row.original.id]?.copies || ''}
          onChange={(e) => {
            const copies = Math.min(MAX_LABELS, Math.max(0, Math.floor(Number(e.target.value) || 0)));
            setChosen((c) => ({ ...c, [row.original.id]: { row: row.original, copies } }));
          }} />
      ),
    },
  ], [t, type, chosen]);

  const print = async () => {
    setPrinting(true);
    try {
      printHtml(await labelsHtml(labels, size, (d) => t('fields.expires', { date: formatDate(d) })));
    } catch {
      toast.error(t('labels.printFailed'));
    } finally {
      setPrinting(false);
    }
  };
  return (
    <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_18rem]">
      <div className="min-w-0 space-y-3">
        <FilterBar list={list} searchLabel={t('common.search')} searchPlaceholder={t(`labels.search.${type}`)}
          actions={<Button variant="outline" disabled={!query.data?.data.length}
            onClick={() => setChosen((c) => ({ ...c, ...Object.fromEntries((query.data?.data ?? []).map((r) => [r.id, { row: r, copies: c[r.id]?.copies || 1 }])) }))}>{t('labels.onePerRow')}</Button>}>
          <Select value={type} onValueChange={(v) => { setChosen({}); list.setFilter('type', v); }}>
            <SelectTrigger aria-label={t('labels.type')} className="w-40"><SelectValue /></SelectTrigger>
            <SelectContent>{LABEL_TYPES.map((k) => <SelectItem key={k} value={k}>{t(`types.${k}`)}</SelectItem>)}</SelectContent>
          </Select>
        </FilterBar>
        <DataTable {...listTableProps(list, query.data?.total)} label={t('labels.tableLabel')} itemLabel={t('labels.itemLabel')} columns={columns} data={query.data?.data}
          getRowId={(r) => r.id} loading={query.isLoading} error={query.error} onRetry={() => query.refetch()}
          empty={{ title: t(`labels.empty.${type}`) }} />
      </div>
      <aside aria-label={t('labels.printTitle')} className="h-fit space-y-3 rounded-lg border border-border bg-card p-4">
        <h2 className="text-sm font-semibold">{t('labels.printTitle')}</h2>
        <Select value={size.id} onValueChange={(v) => { setSizeId(v); localStorage.setItem(SIZE_KEY, v); }}>
          <SelectTrigger aria-label={t('labels.size')}><SelectValue /></SelectTrigger>
          <SelectContent>{LABEL_SIZES.map((s) => <SelectItem key={s.id} value={s.id}>{t(s.sheet ? 'labels.sizeSheet' : 'labels.sizeRoll', { width: s.width, height: s.height, count: s.sheet ? s.sheet.cols * s.sheet.rows : 1 })}</SelectItem>)}</SelectContent>
        </Select>
        {preview && (
          <div className="overflow-hidden rounded border border-border bg-[#fff]" style={{ aspectRatio: `${size.width} / ${size.height}` }}>
            {/* Dokumen label yang sama dengan hasil cetak, diperkecil agar muat di panel. */}
            <iframe title={t('labels.preview')} srcDoc={preview} sandbox="" tabIndex={-1} className="pointer-events-none origin-top-left border-0"
              style={{ width: `${size.width}mm`, height: `${size.height}mm`, transform: `scale(${Math.min(1.3, 66 / size.width)})` }} />
          </div>
        )}
        <p className="text-sm text-muted-foreground" role="status">{t('labels.total', { count: total })}</p>
        {total > MAX_LABELS && <p role="alert" className="text-sm text-danger-text">{t('labels.tooMany', { max: MAX_LABELS })}</p>}
        <Button className="w-full" disabled={total === 0 || total > MAX_LABELS || printing} onClick={() => void print()}><Printer aria-hidden />{t('labels.print')}</Button>
        {total > 0 && <Button variant="ghost" size="sm" className="w-full" onClick={() => setChosen({})}>{t('labels.clear')}</Button>}
        <p className="text-xs text-muted-foreground">{t('labels.printHint')}</p>
      </aside>
    </div>
  );
}
