import { describe, expect, it } from 'vitest';
import { parseAmount, parseTrialBalance } from './common';

const ERR = { code: 'kode kosong', amount: 'nilai salah' };

describe('parseAmount', () => {
  it.each([
    ['1.234.567,89', 1234567.89],
    ['1,234,567.89', 1234567.89],
    ['1500', 1500],
    ['1.500', 1500],
    ['12.345.678', 12345678],
    ['1,5', 1.5],
    ['962,50', 962.5],
    ['62.5', 62.5],
    ['0,250', 0.25],
    ['(500)', -500],
    ['-1.000', -1000],
    ['Rp 2.000.000', 2000000],
    ['', 0],
    ['-', 0],
  ])('%s → %s', (raw, expected) => {
    expect(parseAmount(raw)).toBeCloseTo(expected, 6);
  });

  it('mengembalikan NaN untuk teks yang tidak terbaca', () => {
    expect(parseAmount('abc')).toBeNaN();
    expect(parseAmount('1.2.3,4.5')).toBeNaN();
  });
});

describe('parseTrialBalance', () => {
  it('membaca tempelan Excel dengan judul kolom, lawan entitas, dan nilai format Indonesia', () => {
    const res = parseTrialBalance(
      'Kode\tNama Akun\tDebit\tKredit\tLawan\n1100\tKas\t962,50\t\t\n2100\tHutang ke induk\t\t62,50\tINDUK\n3100\tModal\t\t900\t\n9999\tKosong\t0\t0\t',
      ERR,
    );
    expect(res.hasHeader).toBe(true);
    expect(res.problem).toBeNull();
    expect(res.rows).toHaveLength(3);
    expect(res.rows[1]).toMatchObject({ line: 3, sourceCode: '2100', sourceName: 'Hutang ke induk', debit: 0, credit: 62.5, counterpartyCode: 'INDUK', error: null });
    expect(res.totalDebit).toBe(962.5);
    expect(res.totalCredit).toBe(962.5);
  });

  it('tanpa judul kolom memakai urutan kode | nama | debit | kredit | lawan (CSV titik koma)', () => {
    const res = parseTrialBalance('1100;Kas;1.000;;\n4100;Penjualan;;1.000;ANAK2', ERR);
    expect(res.hasHeader).toBe(false);
    expect(res.rows.map((r) => [r.sourceCode, r.debit, r.credit, r.counterpartyCode])).toEqual([['1100', 1000, 0, ''], ['4100', 0, 1000, 'ANAK2']]);
  });

  it('satu kolom saldo bertanda: negatif menjadi kredit', () => {
    const res = parseTrialBalance('Kode,Nama,Saldo\n1100,Kas,"1,500.25"\n3100,Modal,(1500.25)', ERR);
    expect(res.rows.map((r) => [r.debit, r.credit])).toEqual([[1500.25, 0], [0, 1500.25]]);
    expect(res.totalDebit).toBe(res.totalCredit);
  });

  it('debit negatif pindah ke kredit; baris tanpa kode atau nilai salah ditandai', () => {
    const res = parseTrialBalance('Kode\tNama\tDebit\tKredit\n1100\tKas\t-200\t\n\tTanpa kode\t5\t\n1200\tPiutang\tsepuluh\t', ERR);
    expect(res.rows[0]).toMatchObject({ debit: 0, credit: 200, error: null });
    expect(res.rows[1].error).toBe(ERR.code);
    expect(res.rows[2].error).toBe(ERR.amount);
  });

  it('teks kosong atau tanpa baris bernilai', () => {
    expect(parseTrialBalance('', ERR).problem).toBe('empty');
    expect(parseTrialBalance('Kode\tNama\tDebit\tKredit\n1100\tKas\t0\t0', ERR).problem).toBe('empty');
    expect(parseTrialBalance('1100;Kas', ERR).problem).toBe('columns');
  });
});
