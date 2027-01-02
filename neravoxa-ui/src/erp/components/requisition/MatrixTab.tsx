/**
 * Matriks otorisasi SPP: jabatan & pemegangnya, dan level persetujuan berdasarkan batas nilai. Lihat terbuka;
 * ubah hanya untuk admin pengaturan. Perubahan berlaku untuk pengajuan SPP berikutnya.
 */
import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Pencil, Plus, Save, Trash2, Users } from 'lucide-react';
import { toast } from 'sonner';
import api from '@/lib/api';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { NumberInput } from '@/components/ui/number-input';
import { Switch } from '@/components/ui/switch';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { Field, StatusBadge } from '@/components/shared';
import { FormError, OverlayBody, OverlayFooter, OverlayHeader } from '../sales/dialog-parts-b';
import { dialogShellClass } from '../sales/dialog-classes-b';
import { APPROVAL_BASE, MATRIX_BASE, errorMessage, money, num, type ErpUser, type Level, type Position } from './common';

interface LevelRow {
  key: string;
  positionId: string;
  minAmount: string;
  isActive: boolean;
}

export default function MatrixTab({ canAdmin }: { canAdmin: boolean }) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const { data: positions } = useQuery({
    queryKey: ['requisition', 'positions'],
    queryFn: async () => (await api.get<Position[]>(`${MATRIX_BASE}/positions`)).data,
  });
  const { data: levels } = useQuery({
    queryKey: ['requisition', 'levels'],
    queryFn: async () => (await api.get<Level[]>(`${MATRIX_BASE}/levels`)).data,
  });
  const [rows, setRows] = useState<LevelRow[]>([]);
  const [dirty, setDirty] = useState(false);
  const [error, setError] = useState('');
  const [positionDialog, setPositionDialog] = useState<{ open: boolean; row: Position | null }>({ open: false, row: null });
  const [membersFor, setMembersFor] = useState<Position | null>(null);
  useEffect(() => {
    if (levels && !dirty) {
      setRows(levels.map((l) => ({ key: l.id, positionId: l.positionId, minAmount: String(num(l.minAmount)), isActive: l.isActive })));
    }
  }, [levels, dirty]);
  const saveLevels = useMutation({
    mutationFn: () => api.put(`${MATRIX_BASE}/levels`, {
      levels: rows.map((r, i) => ({ levelNo: i + 1, positionId: r.positionId, minAmount: Number(r.minAmount || 0), isActive: r.isActive })),
    }),
    onSuccess: () => {
      toast.success(t('matrix.levelsSaved'));
      setDirty(false);
      setError('');
      queryClient.invalidateQueries({ queryKey: ['requisition'] });
    },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const update = (key: string, patch: Partial<LevelRow>) => {
    setDirty(true);
    setRows((prev) => prev.map((r) => (r.key === key ? { ...r, ...patch } : r)));
  };
  const activePositions = (positions ?? []).filter((p) => p.isActive);

  return (
    <div className="space-y-4">
      <Card>
        <CardHeader><CardTitle className="text-base">{t('matrix.levelsTitle')}</CardTitle></CardHeader>
        <CardContent className="space-y-3">
          <p className="text-sm text-muted-foreground">{t('matrix.levelsHint')}</p>
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <thead className="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th className="w-16 px-2 py-1.5 text-left">{t('matrix.level')}</th>
                  <th className="px-2 py-1.5 text-left">{t('matrix.position')}</th>
                  <th className="w-48 px-2 py-1.5 text-right">{t('matrix.minAmount')}</th>
                  <th className="w-20 px-2 py-1.5 text-left">{t('matrix.active')}</th>
                  <th className="w-12" />
                </tr>
              </thead>
              <tbody>
                {rows.map((r, i) => (
                  <tr key={r.key} className="border-t border-border">
                    <td className="px-2 py-1.5 font-medium">L{i + 1}</td>
                    <td className="px-2 py-1">
                      {canAdmin ? (
                        <Select value={r.positionId} onValueChange={(v) => update(r.key, { positionId: v ?? r.positionId })}>
                          <SelectTrigger className="h-8" aria-label={t('matrix.position')}><SelectValue placeholder={t('matrix.choosePosition')} /></SelectTrigger>
                          <SelectContent>{activePositions.map((p) => <SelectItem key={p.id} value={p.id}>{p.name}</SelectItem>)}</SelectContent>
                        </Select>
                      ) : (positions ?? []).find((p) => p.id === r.positionId)?.name}
                    </td>
                    <td className="px-2 py-1 text-right">
                      {canAdmin ? <NumberInput aria-label={t('matrix.minAmount')} min={0} step="any" value={r.minAmount} onChange={(e) => update(r.key, { minAmount: e.target.value })} />
                        : <span className="num">≥ {money(r.minAmount)}</span>}
                    </td>
                    <td className="px-2 py-1"><Switch aria-label={`${t('matrix.active')} — L${i + 1}`} checked={r.isActive} disabled={!canAdmin} onCheckedChange={(v: boolean) => update(r.key, { isActive: v })} /></td>
                    <td className="px-2 py-1 text-right">
                      {canAdmin && (
                        <Button variant="ghost" size="icon" aria-label={t('matrix.removeLevel', { n: i + 1 })}
                          onClick={() => { setDirty(true); setRows((prev) => prev.filter((x) => x.key !== r.key)); }}>
                          <Trash2 aria-hidden />
                        </Button>
                      )}
                    </td>
                  </tr>
                ))}
                {rows.length === 0 && <tr><td colSpan={5} className="px-2 py-4 text-center text-muted-foreground">{t('matrix.noLevels')}</td></tr>}
              </tbody>
            </table>
          </div>
          <FormError message={error} />
          {canAdmin && (
            <div className="flex flex-wrap justify-between gap-2">
              <Button variant="outline" size="sm" disabled={activePositions.length === 0}
                onClick={() => { setDirty(true); setRows((prev) => [...prev, { key: Math.random().toString(36).slice(2), positionId: activePositions[0]?.id ?? '', minAmount: prev.length ? prev[prev.length - 1].minAmount : '0', isActive: true }]); }}>
                <Plus aria-hidden />{t('matrix.addLevel')}
              </Button>
              <Button onClick={() => saveLevels.mutate()} disabled={!dirty || saveLevels.isPending || rows.some((r) => !r.positionId)}><Save aria-hidden />{t('matrix.saveLevels')}</Button>
            </div>
          )}
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle className="flex flex-wrap items-center justify-between gap-2 text-base">
            <span>{t('matrix.positionsTitle')}</span>
            {canAdmin && <Button size="sm" onClick={() => setPositionDialog({ open: true, row: null })}><Plus aria-hidden />{t('matrix.addPosition')}</Button>}
          </CardTitle>
        </CardHeader>
        <CardContent>
          <div className="overflow-x-auto rounded-md border border-border">
            <table className="w-full text-sm">
              <tbody>
                {(positions ?? []).map((p) => (
                  <tr key={p.id} className="border-t border-border first:border-t-0">
                    <td className="px-2 py-1.5">
                      <span className="font-medium">{p.name}</span> <span className="text-xs text-muted-foreground">{p.code}</span>
                      <span className="block text-xs text-muted-foreground">
                        {p.members.length ? p.members.map((m) => m.fullName).join(', ') : t('matrix.noMembers')}
                      </span>
                    </td>
                    <td className="px-2 py-1.5">{!p.isActive && <StatusBadge status="Inactive" label={t('matrix.inactive')} tone="neutral" />}</td>
                    <td className="px-2 py-1 text-right">
                      {canAdmin && (
                        <>
                          <Button size="sm" variant="ghost" onClick={() => setMembersFor(p)}><Users aria-hidden />{t('matrix.members')}</Button>
                          <Button size="sm" variant="ghost" onClick={() => setPositionDialog({ open: true, row: p })}><Pencil aria-hidden />{t('matrix.edit')}</Button>
                        </>
                      )}
                    </td>
                  </tr>
                ))}
                {(positions ?? []).length === 0 && <tr><td className="px-2 py-4 text-center text-muted-foreground">{t('matrix.noPositions')}</td></tr>}
              </tbody>
            </table>
          </div>
        </CardContent>
      </Card>
      {!canAdmin && <p className="text-xs text-muted-foreground">{t('matrix.readOnly')}</p>}
      {positionDialog.open && <PositionDialog row={positionDialog.row} onClose={() => setPositionDialog({ open: false, row: null })} />}
      {membersFor && <MembersDialog position={membersFor} onClose={() => setMembersFor(null)} />}
    </div>
  );
}

function PositionDialog({ row, onClose }: { row: Position | null; onClose: () => void }) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const [code, setCode] = useState(row?.code ?? '');
  const [name, setName] = useState(row?.name ?? '');
  const [isActive, setIsActive] = useState(row?.isActive ?? true);
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => (row ? api.put(`${MATRIX_BASE}/positions/${row.id}`, { code, name, isActive }) : api.post(`${MATRIX_BASE}/positions`, { code, name, isActive })),
    onSuccess: () => { toast.success(t('matrix.positionSaved')); queryClient.invalidateQueries({ queryKey: ['requisition'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="sm" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{row ? t('matrix.editPosition', { name: row.name }) : t('matrix.addPosition')}</DialogTitle>
          <DialogDescription>{t('matrix.positionDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Field label={t('matrix.code')} required><Input value={code} onChange={(e) => setCode(e.target.value)} placeholder="MGR" /></Field>
          <Field label={t('matrix.name')} required><Input value={name} onChange={(e) => setName(e.target.value)} placeholder={t('matrix.namePlaceholder')} /></Field>
          <label className="flex items-center gap-3"><Switch checked={isActive} onCheckedChange={(v: boolean) => setIsActive(v)} /><span className="text-sm">{t('matrix.active')}</span></label>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={!code.trim() || !name.trim() || save.isPending}>{t('common.save')}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}

function MembersDialog({ position, onClose }: { position: Position; onClose: () => void }) {
  const { t } = useTranslation('requisition');
  const queryClient = useQueryClient();
  const { data: users } = useQuery({
    queryKey: ['requisition', 'users'],
    queryFn: async () => (await api.get<ErpUser[]>(`${APPROVAL_BASE}/users`)).data,
    staleTime: 60_000,
  });
  const [picked, setPicked] = useState<Set<string>>(new Set(position.members.map((m) => m.userId)));
  const [search, setSearch] = useState('');
  const [error, setError] = useState('');
  const save = useMutation({
    mutationFn: () => api.put(`${MATRIX_BASE}/positions/${position.id}/members`, { userIds: [...picked] }),
    onSuccess: () => { toast.success(t('matrix.membersSaved')); queryClient.invalidateQueries({ queryKey: ['requisition'] }); onClose(); },
    onError: (err) => setError(errorMessage(err, t('common.failed'))),
  });
  const shown = (users ?? []).filter((u) => !search || `${u.fullName} ${u.email}`.toLowerCase().includes(search.toLowerCase()));
  return (
    <Dialog open onOpenChange={(o) => !o && !save.isPending && onClose()}>
      <DialogContent size="md" className={dialogShellClass}>
        <OverlayHeader>
          <DialogTitle>{t('matrix.membersTitle', { name: position.name })}</DialogTitle>
          <DialogDescription>{t('matrix.membersDescription')}</DialogDescription>
        </OverlayHeader>
        <OverlayBody className="gap-3">
          <Input placeholder={t('common.search')} aria-label={t('common.search')} value={search} onChange={(e) => setSearch(e.target.value)} />
          <div className="max-h-72 space-y-1 overflow-y-auto">
            {shown.map((u) => (
              <label key={u.id} className="flex items-center gap-2 text-sm">
                <Checkbox checked={picked.has(u.id)} onCheckedChange={(on: boolean) => setPicked((prev) => { const next = new Set(prev); if (on) next.add(u.id); else next.delete(u.id); return next; })} />
                {u.fullName} <span className="text-xs text-muted-foreground">{u.email}</span>
              </label>
            ))}
          </div>
          <FormError message={error} />
        </OverlayBody>
        <OverlayFooter>
          <Button variant="outline" onClick={onClose} disabled={save.isPending}>{t('common.cancel')}</Button>
          <Button onClick={() => save.mutate()} disabled={save.isPending}>{t('matrix.saveMembers', { count: picked.size })}</Button>
        </OverlayFooter>
      </DialogContent>
    </Dialog>
  );
}
