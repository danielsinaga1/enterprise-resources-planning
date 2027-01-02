/** Konsolidasi grup: tipe respons API /consolidation/**, hook bersama, dan parser neraca saldo (tempel dari Excel / CSV). */
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { formatNumber, formatRupiah, toNumber } from '@/lib/format';
import { tokenize } from '../cash-book/cash-book-parse';

export { errorMessage } from '../lotbin/common';
export { previousMonth } from '../fx/common';

export type Num = string | number | null | undefined;
export const KON_BASE = '/consolidation';

export const METHODS = ['Full', 'Proportional'] as const;
export type Method = (typeof METHODS)[number];
export const KINDS = ['Elimination', 'Adjustment', 'Reclass'] as const;
export type AdjKind = (typeof KINDS)[number];
export const SPECIAL_LINES = ['GOODWILL', 'NCI', 'CTA', 'NCI_PROFIT'] as const;
export const SECTIONS = ['ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE', 'ATTRIBUTION'] as const;
export type Section = (typeof SECTIONS)[number];

export interface Entity {
  id: string;
  code: string;
  name: string;
  isParent: boolean;
  currencyCode: string;
  ownershipPct: Num;
  method: Method;
  partyId: string | null;
  partyName: string | null;
  investmentAccountId: string | null;
  investmentAccountNumber: string | null;
  investmentAccountName: string | null;
  investmentCost: Num;
  acquisitionDate: string | null;
  acquisitionEquity: Num;
  equityRate: Num;
  isActive: boolean;
  notes: string | null;
  mapCount: number;
  lastPeriod: string | null;
}

export interface ImportStatus {
  entityId: string;
  code: string;
  name: string;
  currencyCode: string;
  isActive: boolean;
  ownershipPct: Num;
  method: Method;
  importId: string | null;
  lineCount: number | null;
  totalDebit: Num;
  totalCredit: Num;
  fileName: string | null;
  notes: string | null;
  importedAt: string | null;
  importedByName: string | null;
  unmappedCount: number | null;
  icLineCount: number | null;
}

export interface ImportLine {
  lineNo: number;
  sourceCode: string;
  sourceName: string | null;
  counterpartyId: string | null;
  counterpartyCode: string | null;
  debit: Num;
  credit: Num;
  accountId: string | null;
  accountNumber: string | null;
  accountName: string | null;
  rootType: string | null;
}

export interface ImportDetail {
  id: string;
  fileName: string | null;
  notes: string | null;
  lineCount: number;
  totalDebit: Num;
  totalCredit: Num;
  importedAt: string;
  importedByName: string | null;
  entity: Entity;
  period: string;
  status: PeriodStatus;
  lines: ImportLine[];
  unmappedCount: number;
  autoMapped?: number;
}

export interface MapRow {
  sourceCode: string;
  sourceName: string | null;
  accountId: string | null;
  accountNumber: string | null;
  accountName: string | null;
  rootType: string | null;
  lastPeriod: string | null;
  occurrences: number;
}

export interface MapsResponse {
  entity: Entity;
  codes: MapRow[];
  mappedCount: number;
  unmappedCount: number;
  autoMapped?: number;
}

export interface RateRow {
  currencyCode: string;
  defaultClosing: Num;
  defaultClosingDate: string | null;
  defaultAverage: Num;
  averageCount: number;
  closingRate: Num;
  averageRate: Num;
  effectiveClosing: Num;
  effectiveAverage: Num;
  averageSource: 'override' | 'daily' | 'closing' | 'missing';
  entities: string[];
}

export interface RatesResponse {
  period: string;
  periodEnd: string;
  fiscalYearStart: string;
  status: PeriodStatus;
  currencies: RateRow[];
}

export interface AdjLine {
  lineNo: number;
  accountId: string | null;
  accountNumber: string | null;
  accountName: string | null;
  specialLine: string | null;
  description: string | null;
  debit: Num;
  credit: Num;
}

export interface Adjustment {
  id: string;
  number: string;
  kind: AdjKind;
  description: string;
  entityId: string | null;
  entityCode: string | null;
  createdByName: string | null;
  createdAt: string;
  lines: AdjLine[];
  total: Num;
}

export type PeriodStatus = 'Open' | 'Final';

export interface WsEntity {
  id: string;
  code: string;
  name: string;
  isParent: boolean;
  currencyCode: string;
  ownershipPct: Num;
  method: Method;
  factor: Num;
  closingRate: Num;
  averageRate: Num;
  equityRate: Num;
  hasData: boolean;
  included: boolean;
}

export interface WsRow {
  key: string;
  accountId: string | null;
  accountNumber: string | null;
  name: string;
  section: Section;
  special: boolean;
  amounts: Record<string, Num>;
  elimination: Num;
  adjustment: Num;
  consolidated: Num;
}

export interface WsLine {
  key: string;
  accountNumber: string | null;
  name: string;
  debit: Num;
  credit: Num;
  description?: string | null;
}

export interface Elimination {
  id: string;
  kind: 'Intercompany' | 'Investment' | 'NciEquity' | 'NciProfit';
  title: string;
  entityIds: string[];
  lines: WsLine[];
  balanceDifference?: Num;
  transactionDifference?: Num;
  sides?: Array<{ entityId: string; code: string; balance: Num; transaction: Num }>;
  investmentCost?: Num;
  acquisitionEquity?: Num;
  ownershipPct?: Num;
  goodwill?: Num;
  equityAtPeriodEnd?: Num;
  postAcquisitionShare?: Num;
  nciEquity?: Num;
  profit?: Num;
  nciPct?: Num;
}

export interface StatementLine {
  key: string;
  accountNumber: string | null;
  name: string;
  amount: Num;
}

export interface Issue {
  severity: 'error' | 'warning';
  code: string;
  message: string;
  entityId: string | null;
}

export interface Worksheet {
  period: string;
  periodStart: string;
  periodEnd: string;
  fiscalYearStart: string;
  computedAt: string;
  status: PeriodStatus;
  finalizedAt?: string | null;
  finalizedByName?: string | null;
  reopenReason?: string | null;
  reopenedAt?: string | null;
  reopenedByName?: string | null;
  canFinalize: boolean;
  entities: WsEntity[];
  rows: WsRow[];
  totals: Record<Section, Record<string, Num>>;
  statements: {
    profitLoss: { revenue: StatementLine[]; expense: StatementLine[]; totalRevenue: Num; totalExpense: Num; netProfit: Num; nciProfit: Num; ownersProfit: Num };
    balanceSheet: { assets: StatementLine[]; liabilities: StatementLine[]; equity: StatementLine[]; totalAssets: Num; totalLiabilities: Num;
      totalEquity: Num; nci: Num; difference: Num };
  };
  eliminations: Elimination[];
  adjustments: Array<{ id: string; number: string; kind: AdjKind; description: string; entityCode: string | null; lines: WsLine[]; total: Num }>;
  issues: Issue[];
  errorCount: number;
}

export interface PeriodRow {
  period: string;
  status: PeriodStatus;
  finalizedAt: string | null;
  finalizedByName: string | null;
  reopenReason: string | null;
  reopenedAt: string | null;
  reopenedByName: string | null;
  importCount: number;
  adjustmentCount: number;
}

export interface GroupAccount {
  id: string;
  accountNumber: string;
  name: string;
  rootType: string;
  isGroup: boolean;
}

export function num(v: Num): number {
  return toNumber(v) ?? 0;
}

/** Rupiah lembar kerja: tanpa simbol, negatif dalam kurung. */
export function amt(v: Num): string {
  return formatRupiah(v, { symbol: false, negative: 'parens' });
}

/** Nilai mata uang lokal neraca saldo (hingga 2 desimal). */
export function localAmt(v: Num): string {
  return formatNumber(v, { maxDecimals: 2 });
}

export function rateText(v: Num): string {
  return v == null ? '—' : formatNumber(v, { maxDecimals: 6 });
}

export function isPeriod(v: string): boolean {
  return /^\d{4}-(0[1-9]|1[0-2])$/.test(v);
}

export function useEntities() {
  return useQuery({
    queryKey: ['consolidation', 'entities'],
    queryFn: async () => (await api.get<Entity[]>(`${KON_BASE}/entities`)).data,
    staleTime: 30_000,
  });
}

/** Akun detail (bukan induk) bagan akun ERP ini = akun grup konsolidasi. */
export function useGroupAccounts() {
  return useQuery({
    queryKey: ['coa', 'flat', 'detail'],
    queryFn: async () => {
      const res = await api.get('/coa/flat');
      const all = (res.data?.data ?? res.data) as GroupAccount[];
      return all.filter((a) => !a.isGroup);
    },
    staleTime: 60_000,
  });
}

export function accountLabel(a: { accountNumber: string | null; name: string | null }): string {
  return [a.accountNumber, a.name].filter(Boolean).join(' ');
}

// ───────────────────────────── parser neraca saldo ─────────────────────────────

/**
 * Nominal teks → angka: "1.234.567,89" (ID), "1,234,567.89" (EN), "1234567.89", "(500)" / "-500" negatif, "Rp" diabaikan.
 * Satu pemisah diikuti tepat tiga digit dibaca ribuan ("1.500" = 1500). NaN bila tak terbaca; kosong = 0.
 */
export function parseAmount(raw: string): number {
  let s = (raw ?? '').replace(/rp\.?/gi, '').replace(/[\s ]/g, '');
  if (s === '' || /^[-–]$/.test(s)) return 0;
  let negative = false;
  if (/^\(.*\)$/.test(s)) {
    negative = true;
    s = s.slice(1, -1);
  }
  if (s.startsWith('-') || s.startsWith('–')) {
    negative = !negative;
    s = s.slice(1);
  }
  if (!/^[0-9.,]+$/.test(s) || !/[0-9]/.test(s)) return NaN;
  const lastDot = s.lastIndexOf('.');
  const lastComma = s.lastIndexOf(',');
  let normalized: string;
  if (lastDot >= 0 && lastComma >= 0) {
    const decimal = lastDot > lastComma ? '.' : ',';
    const thousands = decimal === '.' ? ',' : '.';
    normalized = s.split(thousands).join('').replace(decimal, '.');
  } else if (lastDot >= 0 || lastComma >= 0) {
    const sep = lastDot >= 0 ? '.' : ',';
    const parts = s.split(sep);
    const tail = parts[parts.length - 1];
    const thousands = parts.length > 2 || (tail.length === 3 && parts[0].length > 0 && parts[0].length <= 3 && parts[0] !== '0');
    normalized = thousands ? parts.join('') : `${parts[0]}.${tail}`;
  } else {
    normalized = s;
  }
  if ((normalized.match(/\./g) ?? []).length > 1) return NaN;
  const n = Number(normalized);
  if (!Number.isFinite(n)) return NaN;
  return negative ? -n : n;
}

export interface ParsedTbRow {
  /** Nomor baris di teks sumber (1 = baris pertama, termasuk judul kolom). */
  line: number;
  sourceCode: string;
  sourceName: string;
  debit: number;
  credit: number;
  counterpartyCode: string;
  error: string | null;
}

export interface ParsedTb {
  rows: ParsedTbRow[];
  hasHeader: boolean;
  totalDebit: number;
  totalCredit: number;
  /** Masalah umum (kosong, kolom wajib tidak ada). */
  problem: 'empty' | 'columns' | null;
}

const HEADERS: Record<'code' | 'name' | 'debit' | 'credit' | 'balance' | 'counterparty', string[]> = {
  code: ['kode', 'kode akun', 'no akun', 'no. akun', 'nomor akun', 'akun', 'account', 'account code', 'account no', 'code', 'coa'],
  name: ['nama', 'nama akun', 'account name', 'name', 'keterangan', 'uraian', 'description'],
  debit: ['debit', 'debet', 'dr', 'saldo debit'],
  credit: ['kredit', 'credit', 'cr', 'saldo kredit'],
  balance: ['saldo', 'balance', 'nilai', 'amount'],
  counterparty: ['lawan', 'lawan entitas', 'entitas lawan', 'counterparty', 'partner', 'ic', 'antar perusahaan', 'intercompany'],
};

function detectDelimiter(text: string): string {
  const first = text.split(/\r?\n/).filter((l) => l.trim()).slice(0, 5).join('\n');
  if (first.includes('\t')) return '\t';
  const semi = (first.match(/;/g) ?? []).length;
  const comma = (first.match(/,/g) ?? []).length;
  return semi >= comma && semi > 0 ? ';' : ',';
}

const norm = (s: string) => s.trim().toLowerCase().replace(/\s+/g, ' ');

type Col = keyof typeof HEADERS;

function headerMap(cells: string[]): Partial<Record<Col, number>> | null {
  const found: Partial<Record<Col, number>> = {};
  cells.forEach((c, i) => {
    const n = norm(c);
    (Object.keys(HEADERS) as Col[]).forEach((k) => {
      if (found[k] === undefined && HEADERS[k].includes(n)) found[k] = i;
    });
  });
  return found.code !== undefined && (found.debit !== undefined || found.credit !== undefined || found.balance !== undefined) ? found : null;
}

/**
 * Neraca saldo dari teks tempel (tab dari Excel) atau CSV (; atau ,). Dengan judul kolom: kode, nama, debit, kredit (atau satu kolom
 * saldo bertanda), lawan entitas. Tanpa judul: kode | nama | debit | kredit | lawan. Nilai negatif pindah sisi; baris bernilai nol
 * dilewati. Kode lawan entitas = kode entitas grup (mis. INDUK).
 */
export function parseTrialBalance(text: string, errors: { code: string; amount: string }): ParsedTb {
  const clean = (text ?? '').replace(/^﻿/, '');
  const table = tokenize(clean, detectDelimiter(clean)).map((r) => r.map((c) => c.trim()));
  if (table.length === 0) return { rows: [], hasHeader: false, totalDebit: 0, totalCredit: 0, problem: 'empty' };
  const header = headerMap(table[0]);
  const cols: Partial<Record<Col, number>> = header ?? { code: 0, name: 1, debit: 2, credit: 3, counterparty: 4 };
  const body = header ? table.slice(1) : table;
  if (!header && table[0].length < 3) return { rows: [], hasHeader: false, totalDebit: 0, totalCredit: 0, problem: 'columns' };
  const cell = (r: string[], c: number | undefined) => (c === undefined ? '' : r[c] ?? '');
  const rows: ParsedTbRow[] = [];
  let totalDebit = 0;
  let totalCredit = 0;
  body.forEach((r, i) => {
    const line = i + (header ? 2 : 1);
    const code = cell(r, cols.code);
    const name = cell(r, cols.name);
    let net: number;
    if (cols.balance !== undefined && cols.debit === undefined && cols.credit === undefined) {
      net = parseAmount(cell(r, cols.balance));
    } else {
      net = parseAmount(cell(r, cols.debit)) - parseAmount(cell(r, cols.credit));
    }
    let error: string | null = null;
    if (!code) error = errors.code;
    else if (Number.isNaN(net)) error = errors.amount;
    const rounded = Number.isNaN(net) ? 0 : Math.round(net * 100) / 100;
    if (!error && rounded === 0) return;
    const debit = rounded > 0 ? rounded : 0;
    const credit = rounded < 0 ? -rounded : 0;
    totalDebit += debit;
    totalCredit += credit;
    rows.push({ line, sourceCode: code, sourceName: name, debit, credit, counterpartyCode: cell(r, cols.counterparty), error });
  });
  return {
    rows, hasHeader: !!header, totalDebit: Math.round(totalDebit * 100) / 100, totalCredit: Math.round(totalCredit * 100) / 100,
    problem: rows.length === 0 ? 'empty' : null,
  };
}

/** Nama baris lembar kerja: baris khusus diterjemahkan, akun memakai nomor + nama. */
export function rowLabel(r: { key: string; accountNumber: string | null; name: string }, special: (k: string) => string): string {
  return r.key.startsWith('@') ? special(r.key.slice(1)) : accountLabel(r);
}
