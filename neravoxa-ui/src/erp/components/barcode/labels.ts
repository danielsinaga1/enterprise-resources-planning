/** HTML label siap cetak: ukuran, isi, dan pencetakan lewat iframe tersembunyi (tanpa bilah navigasi aplikasi). */
import { createElement } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import type { LabelRow } from './common';

export interface LabelSize {
  id: string;
  width: number;
  height: number;
  /** Lembar stiker A4: kolom × baris per halaman; tanpa ini = printer label, satu label per halaman. */
  sheet?: { cols: number; rows: number; top: number };
}

/** Ukuran dalam milimeter. a4-24 = lembar stiker 70 × 37 mm (3 × 8). */
export const LABEL_SIZES: LabelSize[] = [
  { id: '50x30', width: 50, height: 30 },
  { id: '70x40', width: 70, height: 40 },
  { id: '100x50', width: 100, height: 50 },
  { id: 'a4-24', width: 70, height: 37, sheet: { cols: 3, rows: 8, top: 0.5 } },
];
export const MAX_LABELS = 1000;

export interface PrintLabel {
  row: LabelRow;
  copies: number;
}

export function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c] as string));
}

/** SVG QR sebagai teks. Zona tenang 2 modul: kertas label sudah putih di sekelilingnya. */
export async function qrSvg(payload: string): Promise<string> {
  const { renderToStaticMarkup } = await import('react-dom/server');
  return renderToStaticMarkup(createElement(QRCodeSVG, { value: payload, level: 'M', marginSize: 2, size: 128 }));
}

export async function labelsHtml(labels: PrintLabel[], size: LabelSize, expiryText: (date: string) => string): Promise<string> {
  const qr = Math.min(size.height - 4, size.width * 0.44);
  const font = size.height / 10;
  const cells: string[] = [];
  for (const { row, copies } of labels) {
    const html = `<div class="label"><div class="qr">${await qrSvg(row.payload)}</div><div class="text">`
      + `<div class="title">${escapeHtml(row.title)}</div>`
      + (row.subtitle ? `<div class="sub">${escapeHtml(row.subtitle)}</div>` : '')
      + (row.detail ? `<div class="detail">${escapeHtml(row.detail)}</div>` : '')
      + (row.expiryDate ? `<div class="detail">${escapeHtml(expiryText(row.expiryDate))}</div>` : '')
      + '</div></div>';
    for (let i = 0; i < copies; i += 1) cells.push(html);
  }
  const perPage = size.sheet ? size.sheet.cols * size.sheet.rows : 1;
  const pages: string[] = [];
  for (let i = 0; i < cells.length; i += perPage) pages.push(`<section class="page">${cells.slice(i, i + perPage).join('')}</section>`);
  const page = size.sheet ? '210mm 297mm' : `${size.width}mm ${size.height}mm`;
  return `<!doctype html><html><head><meta charset="utf-8"><title>Label</title><style>
    @page{size:${page};margin:0}*{box-sizing:border-box}html,body{margin:0;padding:0;background:#fff;color:#000}
    body{font-family:system-ui,-apple-system,'Segoe UI',sans-serif;-webkit-print-color-adjust:exact;print-color-adjust:exact}
    .page{display:grid;grid-template-columns:repeat(${size.sheet?.cols ?? 1},${size.width}mm);grid-auto-rows:${size.height}mm;padding-top:${size.sheet?.top ?? 0}mm;overflow:hidden}
    .page:not(:last-child){break-after:page}
    .label{display:flex;align-items:center;gap:1.5mm;padding:1.5mm;overflow:hidden;width:${size.width}mm;height:${size.height}mm}
    .qr{flex:none;width:${qr}mm;height:${qr}mm}.qr svg{display:block;width:100%;height:100%}
    .text{min-width:0;flex:1;line-height:1.2}
    .title{font-size:${font}mm;font-weight:700;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden}
    .sub{font-size:${font * 0.72}mm;margin-top:.6mm;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
    .detail{font-size:${font * 0.66}mm;margin-top:.4mm;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    </style></head><body>${pages.join('')}</body></html>`;
}

export function printHtml(html: string): void {
  const frame = document.createElement('iframe');
  Object.assign(frame.style, { position: 'fixed', width: '0', height: '0', border: '0' });
  document.body.appendChild(frame);
  const doc = frame.contentWindow?.document;
  if (!doc) return;
  doc.open();
  doc.write(html);
  doc.close();
  setTimeout(() => {
    frame.contentWindow?.focus();
    frame.contentWindow?.print();
    setTimeout(() => frame.remove(), 1000);
  }, 100);
}
