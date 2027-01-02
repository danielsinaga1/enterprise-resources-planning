import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { daysFromTodayIso, monthStartIso, toLocalIso, todayIso } from './dates';

// Jam dibangun dari komponen LOKAL, jadi hasilnya sama di zona waktu mana pun. Bedanya dengan UTC
// terlihat di zona timur UTC (dini hari) dan barat UTC (malam); keduanya diuji di sini.
const at = (y: number, m: number, d: number, h: number, min = 0) => vi.setSystemTime(new Date(y, m - 1, d, h, min));

describe('tanggal kalender lokal', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('todayIso memakai hari lokal pada dini hari dan larut malam', () => {
    at(2027, 1, 1, 0, 30);
    expect(todayIso()).toBe('2027-01-01');
    at(2027, 1, 1, 23, 30);
    expect(todayIso()).toBe('2027-01-01');
  });

  it('daysFromTodayIso melewati batas bulan dan tahun', () => {
    at(2026, 12, 31, 0, 30);
    expect(daysFromTodayIso(0)).toBe('2026-12-31');
    expect(daysFromTodayIso(1)).toBe('2027-01-01');
    expect(daysFromTodayIso(30)).toBe('2027-01-30');
    expect(daysFromTodayIso(-31)).toBe('2026-11-30');
  });

  it('monthStartIso tetap tanggal 1, bukan hari terakhir bulan sebelumnya', () => {
    at(2027, 1, 1, 0, 5);
    expect(monthStartIso()).toBe('2027-01-01');
    at(2027, 3, 15, 12);
    expect(monthStartIso()).toBe('2027-03-01');
  });

  it('toLocalIso memberi nol di depan bulan dan tanggal satu digit', () => {
    expect(toLocalIso(new Date(2026, 8, 5))).toBe('2026-09-05');
  });
});
