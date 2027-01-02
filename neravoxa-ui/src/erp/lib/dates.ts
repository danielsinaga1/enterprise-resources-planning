/**
 * Calendar days as `YYYY-MM-DD`, read from the user's local clock. Use these for form defaults, report
 * ranges and file names. `new Date().toISOString().slice(0, 10)` gives the UTC day instead, which is still
 * yesterday in Indonesia until 07:00 WIB.
 */
export function toLocalIso(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

/** Today. */
export function todayIso(): string {
  return toLocalIso(new Date());
}

/** The day `days` after today (negative: before), e.g. a default due date. */
export function daysFromTodayIso(days: number): string {
  const d = new Date();
  return toLocalIso(new Date(d.getFullYear(), d.getMonth(), d.getDate() + days));
}

/** First day of the current month. */
export function monthStartIso(): string {
  const d = new Date();
  return toLocalIso(new Date(d.getFullYear(), d.getMonth(), 1));
}
