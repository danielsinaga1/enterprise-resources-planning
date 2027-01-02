/**
 * Uji render halaman modul baru (Pajak, Kawasan Berikat, Permintaan Pembelian, Lot & Rak, Perintah Produksi & BOM,
 * Mutu, Harga & Batas Kredit, Reservasi & Pick List, Pemasok Disetujui, Pusat Biaya & Anggaran, Usulan Pembayaran, Hitung Siklus, Valas & Kurs, Nomor Seri, Pusat Kerja & Kapasitas, Kanban, NCR/FMEA/FAI, Konsolidasi, aturan PPh pemasok × barang, scrap Kawasan Berikat, grup diskon, rebate & komisi, jadwal kirim, izin kerja & kondisi mesin, kontrak & subkontrak, akuntansi proyek, dokumen terkendali) dengan API tiruan (MSW): setiap tab harus tampil tanpa error render maupun console.error, termasuk dialog
 * detail yang dibuka lewat parameter URL. Bukan pengganti uji di browser, tetapi menangkap crash, hook yang salah,
 * dan kunci terjemahan/namespace yang gagal dimuat.
 */
import { Suspense, type ReactElement } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { I18nextProvider } from 'react-i18next';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import '@testing-library/jest-dom/vitest';
import { http, HttpResponse, type JsonBodyType } from 'msw';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { server } from '../../../test/msw/server';
import i18n from '@/i18n';
import Tax from '../Tax';
import BondedZone from '../BondedZone';
import PurchaseRequisitions from '../PurchaseRequisitions';
import LotBin from '../LotBin';
import ProductionOrders from '../ProductionOrders';
import Quality from '../Quality';
import SalesPricing from '../SalesPricing';
import StockReservations from '../StockReservations';
import ApprovedSuppliers from '../ApprovedSuppliers';
import CostBudget from '../CostBudget';
import PaymentRuns from '../PaymentRuns';
import CycleCounts from '../CycleCounts';
import Currencies from '../Currencies';
import SerialNumbers from '../SerialNumbers';
import WorkCenters from '../WorkCenters';
import Kanban from '../Kanban';
import QualityImprovement from '../QualityImprovement';
import Consolidation from '../Consolidation';
import SalesIncentives from '../SalesIncentives';
import DeliverySchedule from '../DeliverySchedule';
import PurchaseContracts from '../PurchaseContracts';
import Projects from '../Projects';
import ProjectDetail from '../ProjectDetail';
import WarehouseScan from '../WarehouseScan';
import BarcodeLabels from '../BarcodeLabels';
import idBarcode from '@/locales/id/barcode.json';
import Documents from '../Documents';
import { GaMaintenancePage } from '../ga/GaMaintenancePage';
import OrderScheduleSection from '@/components/schedule/OrderScheduleSection';
import idTax from '@/locales/id/tax.json';
import idBonded from '@/locales/id/bonded.json';
import idRequisition from '@/locales/id/requisition.json';
import idLotbin from '@/locales/id/lotbin.json';
import idManufacturing from '@/locales/id/manufacturing.json';
import idQuality from '@/locales/id/quality.json';
import idPricing from '@/locales/id/pricing.json';
import idReservation from '@/locales/id/reservation.json';
import idSupplier from '@/locales/id/supplier.json';
import idCosting from '@/locales/id/costing.json';
import idPaymentRun from '@/locales/id/paymentrun.json';
import idCycleCount from '@/locales/id/cyclecount.json';
import idFx from '@/locales/id/fx.json';
import idSerial from '@/locales/id/serial.json';
import idRouting from '@/locales/id/routing.json';
import idKanban from '@/locales/id/kanban.json';
import idQi from '@/locales/id/qimprove.json';
import idKon from '@/locales/id/consolidation.json';
import idIncentive from '@/locales/id/incentive.json';
import idSchedule from '@/locales/id/schedule.json';
import idEam from '@/locales/id/eam.json';
import idPermit from '@/locales/id/permit.json';
import idCondition from '@/locales/id/condition.json';
import idContract from '@/locales/id/contract.json';
import idProject from '@/locales/id/project.json';
import idDocument from '@/locales/id/document.json';

const ITEM = { id: 'item-1', code: 'BRS', name: 'Beras Premium', unit: 'kg', isActive: true };
const WH = { id: 'wh-1', code: 'GDG', name: 'Gudang Utama', isActive: true, isDefault: true };
const page = (rows: JsonBodyType[]) => ({ data: rows, total: rows.length, page: 1, limit: 25 });

const ORDER = {
  id: 'spk-1', orderNumber: 'SPK-202611-0001', date: '2026-11-16', itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg',
  bomId: 'bom-1', bomNumber: 'BOM-202611-0001', bomVersion: '1', plannedQty: 500, producedQty: 200, progressPct: 40, warehouseId: WH.id,
  warehouseName: WH.name, plannedStart: '2026-11-17', plannedEnd: '2026-11-20', salesOrderId: null, salesOrderNumber: null, customerName: null,
  status: 'InProgress', notes: null, completionNote: null, cancelReason: null, releasedAt: null, completedAt: null, cancelledAt: null,
  createdAt: '2026-11-16T01:00:00.000Z', createdByName: 'Admin', isLate: false,
};
const ORDER_DETAIL = {
  ...ORDER,
  lines: [
    { id: 'l1', lineNo: 1, lineType: 'Input', itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', requiredQty: 800, scrapPct: 0, unitValue: null,
      notes: null, averageCost: 5000, actualQty: 320, standardQty: 320, varianceQty: 0, variancePct: 0, remainingQty: 480, available: 100, otherDemand: 50,
      shortage: 380, shortageAll: 430, standardCost: 1600000, manufactured: false },
    { id: 'l2', lineNo: 2, lineType: 'ByProduct', itemId: 'dedak', itemCode: 'DDK', itemName: 'Dedak', unit: 'kg', requiredQty: 150, scrapPct: 0, unitValue: 1500,
      notes: null, averageCost: 0, actualQty: 60, standardQty: 60, varianceQty: 0, variancePct: 0, available: null, otherDemand: null, manufactured: false },
  ],
  runs: [{ id: 'r1', runNumber: 'PR-0001', date: '2026-11-16T02:00:00.000Z', isCancelled: false, materialCost: 1600000, unitHpp: 8000, yieldPct: 62.5, quantity: 200 }],
  drafts: [{ id: 'd1', draftNumber: 'DPR-0001', status: 'Draft', date: '2026-11-16T02:00:00.000Z', quantity: 100 }],
  operations: [{ id: 'op-1', productionOrderId: 'spk-1', opNo: 10, name: 'Giling', workCenterId: 'wc-1', workCenterCode: 'HUL', workCenterName: 'Huller 1',
    hourlyCost: 150000, setupMinutes: 30, runMinutes: 1.2, plannedQty: 500, plannedHours: 10.5, plannedStart: '2026-11-17', plannedEnd: '2026-11-18',
    status: 'InProgress', actualHours: 4, goodQty: '200', scrapQty: '3', startedAt: '2026-11-17T01:00:00.000Z', finishedAt: null, standardCost: 1575000,
    actualCost: 600000, isLate: false, reports: [{ id: 'rep-1', date: '2026-11-17', hours: 4, goodQty: 200, scrapQty: 3, operator: 'Regu A', notes: null,
      createdByName: 'Admin' }] }],
  routing: { operations: 1, done: 0, plannedHours: 10.5, actualHours: 4, standardCost: 1575000, actualCost: 600000, scheduledEnd: '2026-11-21', lateVsPlan: true },
  requisitions: [{ id: 'pr1', prNumber: 'SPP-202611-0001', status: 'Draft', date: '2026-11-16' }],
  summary: { plannedQty: 500, producedQty: 200, inDraftQty: 100, remainingQty: 300, suggestedRunQty: 200, actualMaterialCost: 1600000,
    standardMaterialCost: 1600000, averageUnitHpp: 8000, shortageLines: 1, bomUnitCost: 7592 },
};
const MRP = {
  rows: [{
    itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', level: 1, action: 'Buy', bomId: null, bomLabel: null, salesDemand: 0, orderDemand: 480,
    dependentDemand: 128, dependentFrom: ['Beras Premium'], safetyStock: 50, grossDemand: 608, onHand: 100, orderSupply: 0, purchaseSupply: 0,
    requisitionSupply: 100, net: 458, suggestedQty: 475, plannedOrders: [{ releaseDate: '2026-11-10', dueDate: '2026-11-20', quantity: 475, late: true }],
    messages: [{ type: 'RescheduleIn', source: 'REQUISITION', refId: 'pr1', refNumber: 'SPP-202611-0001', fromDate: '2026-11-25', toDate: '2026-11-20', quantity: 100 }],
    releaseDate: '2026-11-10', dueDate: '2026-11-20', late: true, leadDays: 10, minOrderQty: 50, orderMultiple: 25, averageCost: 5000, suggestedValue: 2375000,
  }],
  warnings: [], generatedAt: '2026-11-16T03:00:00.000Z', summary: { produce: 0, buy: 1, late: 1, messages: 1, buyValue: 2375000 },
};
const INSPECTION = {
  id: 'qc-1', inspectionNumber: 'QC-202611-0001', stage: 'Receipt', stockMovementId: 'mv-1', movementNumber: 'SM-0001', referenceType: 'GoodsReceipt',
  referenceId: 'gr-1', referenceNumber: 'STT-0001', partyName: 'PT Pemasok', sourceCancelled: false, movementDate: '2026-11-16T01:00:00.000Z',
  itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', warehouseName: WH.name, lotId: null, lotNumber: null, quantity: 100, sampleQty: 2,
  result: 'Conditional', acceptedQty: 70, rejectedQty: 30, disposition: null, dispositionNote: null, notes: 'Sebagian basah',
  inspectedAt: '2026-11-16T02:00:00.000Z', inspectedByName: 'Admin', isCancelled: false, cancelReason: null,
  results: [{ name: 'Kadar air', kind: 'Numeric', minValue: null, maxValue: 14, unit: '%', isRequired: true, valueNumeric: 15.2, valuePass: null, valueText: null, passed: false }],
};
const LOT_TRACE = {
  id: 'lot-1', itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', lotNumber: 'L-001', mfgDate: '2026-11-01', expiryDate: '2026-12-01',
  notes: null, daysLeft: 15, quantity: 60,
  locations: [{ warehouseName: WH.name, binCode: 'A-01', quantity: 60 }],
  history: [{ id: 'h1', sourceType: 'Movement', direction: 'In', quantity: 100, date: '2026-11-16T01:00:00.000Z', warehouseName: WH.name, binCode: 'A-01',
    movementId: 'mv-1', movementNumber: 'SM-0001', movementType: 'In', referenceType: 'GoodsReceipt', referenceNumber: 'STT-0001', partyName: 'PT Pemasok',
    transferNumber: null }],
  inspections: [{ id: 'qc-1', inspectionNumber: 'QC-202611-0001', stage: 'Receipt', result: 'Passed', inspectedAt: '2026-11-16T02:00:00.000Z',
    acceptedQty: 100, rejectedQty: 0, disposition: null }],
};

const CREDIT = {
  partyId: 'c1', partyName: 'PT Pelanggan Uji', isActive: true, creditLimit: 1000000, arOutstanding: 500000, openOrders: 600000, exposure: 1100000,
  available: -100000, usagePct: 110, isOverLimit: true, isOnHold: true, holdReason: 'Giro tolak', priceListId: 'pl-1', priceListCode: 'VIP',
  priceListName: 'Harga VIP', updatedAt: '2026-11-16T01:00:00.000Z', mode: 'Block',
};
const SCOPE_NONE = {
  partyId: null, partyName: null, customerGroupId: null, customerGroupCode: null, customerGroupName: null, itemGroupId: null, itemGroupCode: null,
  itemGroupName: null, inventoryItemId: null, serviceItemId: null, itemCode: null, itemName: null, itemUnit: null,
};
const CUST_GROUP = { id: 'cg-1', code: 'DIST', name: 'Distributor', notes: null, isActive: true, memberCount: 1, discountRuleCount: 1, rebateCount: 1,
  updatedAt: '2026-11-20T01:00:00.000Z' };
const ITEM_GROUP = { id: 'ig-1', code: 'PUPUK', name: 'Pupuk', notes: null, isActive: true, memberCount: 1, discountRuleCount: 1, rebateCount: 0,
  updatedAt: '2026-11-20T01:00:00.000Z' };
const DISCOUNT_RULE = { ...SCOPE_NONE, id: 'dr-1', code: 'DIST-PUPUK', name: 'Distributor pupuk', customerGroupId: 'cg-1', customerGroupCode: 'DIST',
  customerGroupName: 'Distributor', itemGroupId: 'ig-1', itemGroupCode: 'PUPUK', itemGroupName: 'Pupuk', minQty: 100, discountPct: 3, validFrom: null,
  validTo: null, isActive: true, notes: null, status: 'Active', updatedAt: '2026-11-20T01:00:00.000Z' };
const SALESPERSON = { id: 'sp-1', code: 'AND', name: 'Andi Sales', userId: null, userName: null, partyId: 's1', partyName: 'PT Agen', phone: '0812',
  email: null, isActive: true, notes: null, customerCount: 2, ruleCount: 1, updatedAt: '2026-11-20T01:00:00.000Z' };
const INCENTIVE_SETTINGS = { discountMode: 'Cascade', commissionBasis: 'Invoiced', rebateAccountId: 'acc-r', rebateAccountNumber: '4.5',
  rebateAccountName: 'Rebate Penjualan', commissionExpenseAccountId: 'acc-e', commissionExpenseAccountNumber: '6.2', commissionExpenseAccountName: 'Beban Komisi',
  commissionPayableAccountId: 'acc-p', commissionPayableAccountNumber: '2.2.8', commissionPayableAccountName: 'Hutang Komisi Penjualan', updatedAt: null,
  canPost: true };
const REBATE = { ...SCOPE_NONE, id: 'rb-1', code: 'RB-DIST', name: 'Rebate distributor', customerGroupId: 'cg-1', customerGroupCode: 'DIST',
  customerGroupName: 'Distributor', basis: 'Value', method: 'Retro', validFrom: '2026-01-01', validTo: '2026-12-31', accountId: null, accountNumber: null,
  accountName: null, isActive: true, notes: null, status: 'Active', tierCount: 2, maxRate: 2, settledTotal: 60000, lastSettledTo: '2026-11-15',
  memberCount: 1, updatedAt: '2026-11-20T01:00:00.000Z' };
const SETTLEMENT = { id: 'rs-1', settlementNumber: 'RBT-202611-0001', agreementId: 'rb-1', agreementCode: 'RB-DIST', agreementName: 'Rebate distributor',
  date: '2026-11-15', periodFrom: '2026-01-01', periodTo: '2026-11-15', totalAmount: 60000, status: 'Posted', notes: null, cancelReason: null,
  journalNumber: 'JV-RBT-202611-0001', journalEntryId: 'je-1', createdByName: 'Admin', createdAt: '2026-11-15T03:00:00.000Z', cancelledByName: null,
  cancelledAt: null, partyCount: 1 };
const COMMISSION_LINE = { lineId: 'l1', invoiceId: 'si-1', invoiceNumber: 'SI-202611-0007', invoiceDate: '2026-11-18T00:00:00.000Z',
  partyName: 'PT Pelanggan Uji', itemName: 'Urea', salespersonId: 'sp-1', salespersonCode: 'AND', salespersonName: 'Andi Sales', kind: 'New', ratePct: 5,
  baseAmount: 1000000, commission: 50000, previous: 0, amount: 50000 };
const COMMISSION_RUN = { id: 'run-1', runNumber: 'KMS-202611-0001', date: '2026-11-15', basis: 'Invoiced', salespersonId: null, salespersonCode: null,
  salespersonName: null, totalAmount: 70000, status: 'Posted', notes: null, cancelReason: null, journalEntryId: 'je-2', journalNumber: 'JV-KMS-202611-0001',
  createdByName: 'Admin', createdAt: '2026-11-15T03:00:00.000Z', cancelledByName: null, cancelledAt: null, lineCount: 2, invoiceCount: 1,
  salespersonCount: 1 };
const PRICE_LIST = {
  id: 'pl-1', code: 'VIP', name: 'Harga VIP', validFrom: '2026-01-01', validTo: null, isActive: true, isDefault: false, notes: null, status: 'Active',
  itemCount: 2, customerCount: 1, updatedAt: '2026-11-16T01:00:00.000Z',
};

const FX_DOC = {
  id: 'fxd-1', docType: 'PurchaseInvoice', docId: 'pi-1', docNumber: 'PI-202611-0001', docDate: '2026-11-05', docStatus: 'PartiallyPaid', partyId: 's1',
  partyName: 'PT Pemasok Impor', currencyCode: 'USD', rate: 15000, foreignTotal: 1000, idrTotal: 15000000, idrOutstanding: 7500000,
  foreignOutstanding: 500, realizedGain: -150000, notes: null,
};

const SN_MOVE = {
  id: 'mv-sn-in', movementNumber: 'SM-202611-0101', date: '2026-11-18T02:00:00.000Z', movementType: 'In', direction: 'In', itemId: ITEM.id,
  itemCode: 'PMP', itemName: 'Pompa Air', unit: 'unit', warehouseId: WH.id, warehouseName: WH.name, quantity: 3, needed: 3, assigned: 1, remaining: 2,
  referenceType: 'GoodsReceipt', referenceId: 'gr-9', referenceNumber: 'STT-0009', partyName: 'PT Pemasok Pompa',
  isCancelled: false, trackSerial: true, trackedSince: '2026-11-01', serialPrefix: 'PMP-', beforeStart: false,
  serials: [{ eventId: 'ev-1', serialId: 'sn-2', serialNo: 'PMP-0002' }], available: [], suggestions: [], sequence: { prefix: 'PMP-', next: 3, width: 4 },
};
const SN_ROW = {
  id: 'sn-1', serialNo: 'PMP-0001', itemId: ITEM.id, itemCode: 'PMP', itemName: 'Pompa Air', unit: 'unit', notes: null, warehouseId: null, warehouseName: null,
  status: 'Delivered', partyName: 'PT Pelanggan Uji', outMovementNumber: 'SM-202611-0102', outMovementType: 'Out', outReferenceType: 'DeliveryOrder',
  outReferenceNumber: 'SJ-0001', outDate: '2026-11-18T03:00:00.000Z', receivedAt: '2026-10-31T16:59:59.999Z', lastActivity: '2026-11-18T03:00:00.000Z',
  deliveredOn: '2026-11-18', warrantyMonths: 12, warrantyUntil: '2027-11-18', warrantyActive: true,
};

const KB_CIRCUIT = {
  id: 'kb-1', code: 'KB-202611-0001', itemId: ITEM.id, itemCode: 'BAN', itemName: 'Ban Dalam', unit: 'pcs', warehouseId: WH.id, warehouseName: WH.name,
  supplyType: 'Purchase', sourceWarehouseId: null, sourceWarehouseName: null, supplierId: 's1', supplierName: 'PT Pemasok Ban', bomId: null, bomNumber: null,
  bomVersion: null, containerQty: 50, leadTimeDays: 3, isActive: true, notes: null, stock: 120, openReplenishments: 1, avgCycleDays: 2.5,
  cards: [
    { id: 'c1', code: 'KB-202611-0001-01', cardNo: 1, status: 'Full', emptiedAt: null, filledAt: '2026-11-17T01:00:00.000Z', replenishmentId: null,
      replenishmentNumber: null, documentNumber: null },
    { id: 'c2', code: 'KB-202611-0001-02', cardNo: 2, status: 'Empty', emptiedAt: '2026-11-18T01:00:00.000Z', filledAt: null, replenishmentId: null,
      replenishmentNumber: null, documentNumber: null },
    { id: 'c3', code: 'KB-202611-0001-03', cardNo: 3, status: 'InProcess', emptiedAt: '2026-11-17T01:00:00.000Z', filledAt: null, replenishmentId: 'r1',
      replenishmentNumber: 'KBR-202611-0001', documentNumber: 'SPP-202611-0009' }],
  cardCount: 3, full: 1, empty: 1, inProcess: 1, coverage: 50, alert: 'Replenish',
};
const KB_REP = {
  id: 'r1', number: 'KBR-202611-0001', circuitId: 'kb-1', circuitCode: 'KB-202611-0001', itemName: 'Ban Dalam', unit: 'pcs', warehouseName: WH.name,
  date: '2026-11-17', supplyType: 'Purchase', cardCount: 1, quantity: 50, documentType: 'PurchaseRequisition', documentId: 'pr1',
  documentNumber: 'SPP-202611-0009', documentStatus: 'Approved', status: 'Open', receivedAt: null, createdByName: 'Admin',
};

const NCR = {
  id: 'ncr-1', ncrNumber: 'NCR-202611-0001', date: '2026-11-18', source: 'Inspection', inspectionId: 'qc-1', inspectionNumber: 'QC-202611-0001',
  itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', warehouseName: WH.name, partyId: 's1', partyName: 'PT Pemasok', quantity: 30,
  defect: 'Kadar air tinggi', description: null, severity: 'Major', status: 'Review', disposition: null, dispositionNote: null, decidedByName: null,
  decidedAt: null, rootCause: null, correctiveAction: null, preventiveAction: null, actionOwner: 'QA', actionDue: '2026-11-10', closedByName: null,
  closedAt: null, cancelReason: null, createdByName: 'Admin', reviewCount: 1, isOverdue: true,
};
const FMEA = {
  id: 'fm-1', fmeaNumber: 'FMEA-202611-0001', title: 'FMEA Penggilingan', fmeaType: 'Process', itemId: null, itemName: null, processName: 'Huller',
  team: 'QA, Produksi', status: 'Draft', actionThreshold: 100, updatedAt: '2026-11-18T01:00:00.000Z', rowCount: 1, maxRpn: 160, highCount: 1, openActions: 0,
};
const FAI = {
  id: 'fai-1', faiNumber: 'FAI-202611-0001', date: '2026-11-18', itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', partyId: 's1',
  partyName: 'PT Pemasok', reason: 'NewSupplier', reference: 'STT-0001', status: 'Draft', decidedByName: null, decidedAt: null, decisionNote: null,
  notes: null, charCount: 2, passCount: 1, failCount: 1,
};

const KON_SUB = {
  id: 'sub-1', code: 'ANAK1', name: 'PT Anak Satu', isParent: false, currencyCode: 'USD', ownershipPct: 80, method: 'Full', partyId: 'p1',
  partyName: 'PT Anak Satu (pelanggan)', investmentAccountId: 'acc-inv', investmentAccountNumber: '1.9', investmentAccountName: 'Investasi entitas anak',
  investmentCost: 12000000, acquisitionDate: '2026-01-01', acquisitionEquity: 1000, equityRate: 14000, isActive: true, notes: null, mapCount: 7,
  lastPeriod: '2026-10',
};
const KON_PARENT = {
  ...KON_SUB, id: 'parent', code: 'INDUK', name: 'PT Induk', isParent: true, currencyCode: 'IDR', ownershipPct: 100, partyId: null, partyName: null,
  investmentAccountId: null, investmentAccountNumber: null, investmentAccountName: null, investmentCost: null, acquisitionDate: null,
  acquisitionEquity: null, equityRate: null, mapCount: 0, lastPeriod: null,
};
const konTotals = (v: number) => ({ parent: v, 'sub-1': v, elimination: 0, adjustment: 0, consolidated: v });
const KON_WS = {
  period: '2026-10', periodStart: '2026-10-01', periodEnd: '2026-10-31', fiscalYearStart: '2026-01-01', computedAt: '2026-11-19T01:00:00.000Z',
  status: 'Open', canFinalize: false, reopenReason: null, errorCount: 1,
  entities: [
    { id: 'parent', code: 'INDUK', name: 'PT Induk', isParent: true, currencyCode: 'IDR', ownershipPct: 100, method: 'Full', factor: 1, closingRate: 1,
      averageRate: 1, equityRate: 1, hasData: true, included: true },
    { id: 'sub-1', code: 'ANAK1', name: 'PT Anak Satu', isParent: false, currencyCode: 'USD', ownershipPct: 80, method: 'Full', factor: 1, closingRate: 16000,
      averageRate: 15000, equityRate: 14000, hasData: true, included: true },
  ],
  rows: [
    { key: 'acc-cash', accountId: 'acc-cash', accountNumber: '1.1.1', name: 'Kas Kecil', section: 'ASSET', special: false,
      amounts: { parent: 5000000, 'sub-1': 15400000 }, elimination: 0, adjustment: 0, consolidated: 20400000 },
    { key: 'acc-inv', accountId: 'acc-inv', accountNumber: '1.9', name: 'Investasi entitas anak', section: 'ASSET', special: false,
      amounts: { parent: 12000000 }, elimination: -12000000, adjustment: 0, consolidated: 0 },
    { key: '@GOODWILL', accountId: null, accountNumber: null, name: 'Goodwill', section: 'ASSET', special: true, amounts: {}, elimination: 800000,
      adjustment: 0, consolidated: 800000 },
    { key: 'acc-cap', accountId: 'acc-cap', accountNumber: '3.3', name: 'Modal Saham', section: 'EQUITY', special: false,
      amounts: { parent: 17000000, 'sub-1': 9800000 }, elimination: -9800000, adjustment: 0, consolidated: 17000000 },
    { key: '@CTA', accountId: null, accountNumber: null, name: 'Selisih kurs penjabaran', section: 'EQUITY', special: true, amounts: { 'sub-1': 2400000 },
      elimination: -480000, adjustment: 0, consolidated: 1920000 },
    { key: '@NCI', accountId: null, accountNumber: null, name: 'KNP', section: 'EQUITY', special: true, amounts: {}, elimination: 4480000, adjustment: 0,
      consolidated: 4480000 },
    { key: 'acc-rev', accountId: 'acc-rev', accountNumber: '4.1', name: 'Penjualan', section: 'REVENUE', special: false,
      amounts: { parent: 3000000, 'sub-1': 12000000 }, elimination: 0, adjustment: 0, consolidated: 15000000 },
    { key: 'acc-exp', accountId: 'acc-exp', accountNumber: '6.1', name: 'Beban Internet', section: 'EXPENSE', special: false, amounts: { 'sub-1': 6000000 },
      elimination: 0, adjustment: 0, consolidated: 6000000 },
    { key: '@NCI_PROFIT', accountId: null, accountNumber: null, name: 'Atribusi KNP', section: 'ATTRIBUTION', special: true, amounts: {},
      elimination: 1200000, adjustment: 0, consolidated: 1200000 },
  ],
  totals: { ASSET: konTotals(1), LIABILITY: konTotals(0), EQUITY: konTotals(2), REVENUE: konTotals(3), EXPENSE: konTotals(4), ATTRIBUTION: konTotals(5) },
  statements: {
    profitLoss: { revenue: [{ key: 'acc-rev', accountNumber: '4.1', name: 'Penjualan', amount: 15000000 }],
      expense: [{ key: 'acc-exp', accountNumber: '6.1', name: 'Beban Internet', amount: 6000000 }], totalRevenue: 15000000, totalExpense: 6000000,
      netProfit: 9000000, nciProfit: 1200000, ownersProfit: 7800000 },
    balanceSheet: { assets: [{ key: 'acc-cash', accountNumber: '1.1.1', name: 'Kas Kecil', amount: 20400000 }, { key: '@GOODWILL', accountNumber: null,
      name: 'Goodwill', amount: 800000 }], liabilities: [], equity: [{ key: 'acc-cap', accountNumber: '3.3', name: 'Modal Saham', amount: 17000000 },
      { key: '@NCI', accountNumber: null, name: 'KNP', amount: 4480000 }, { key: '@PROFIT', accountNumber: null, name: 'Laba', amount: 7800000 }],
    totalAssets: 21200000, totalLiabilities: 0, totalEquity: 29280000, nci: 4480000, difference: -8080000 },
  },
  eliminations: [
    { id: 'ic-INDUK-ANAK1', kind: 'Intercompany', title: 'Eliminasi antar perusahaan INDUK ↔ ANAK1', entityIds: ['parent', 'sub-1'],
      lines: [{ key: 'acc-rev', accountNumber: '4.1', name: 'Penjualan', debit: 1600000, credit: 0 },
        { key: '@IC_DIFF_PL', accountNumber: null, name: 'Selisih', debit: 0, credit: 100000 },
        { key: 'acc-exp', accountNumber: '6.1', name: 'Beban Internet', debit: 0, credit: 1500000 }],
      balanceDifference: 0, transactionDifference: -100000,
      sides: [{ entityId: 'parent', code: 'INDUK', balance: 1000000, transaction: -1600000 }, { entityId: 'sub-1', code: 'ANAK1', balance: -1000000, transaction: 1500000 }] },
    { id: 'inv-ANAK1', kind: 'Investment', title: 'Eliminasi investasi pada ANAK1', entityIds: ['sub-1'],
      lines: [{ key: 'acc-cap', accountNumber: '3.3', name: 'Modal Saham', debit: 9800000, credit: 0 }, { key: '@GOODWILL', accountNumber: null,
        name: 'Goodwill', debit: 800000, credit: 0 }, { key: 'acc-inv', accountNumber: '1.9', name: 'Investasi entitas anak', debit: 0, credit: 10600000 }],
      investmentCost: 12000000, acquisitionEquity: 14000000, ownershipPct: 80, goodwill: 800000, equityAtPeriodEnd: 14000000, postAcquisitionShare: 0,
      nciEquity: 2800000 },
    { id: 'nci-pl-ANAK1', kind: 'NciProfit', title: 'Bagian laba kepentingan nonpengendali ANAK1', entityIds: ['sub-1'],
      lines: [{ key: '@NCI_PROFIT', accountNumber: null, name: 'Atribusi', debit: 1200000, credit: 0 }, { key: '@NCI', accountNumber: null, name: 'KNP',
        debit: 0, credit: 1200000 }], profit: 6000000, nciPct: 20 },
  ],
  adjustments: [],
  issues: [
    { severity: 'error', code: 'UNMAPPED', message: '2 kode akun ANAK1 belum dipetakan ke akun grup (2100, 5100).', entityId: 'sub-1' },
    { severity: 'warning', code: 'IC_DIFFERENCE', message: 'Transaksi antar perusahaan INDUK ↔ ANAK1 tidak cocok.', entityId: 'sub-1' },
  ],
};
const KON_IMPORT = {
  entityId: 'sub-1', code: 'ANAK1', name: 'PT Anak Satu', currencyCode: 'USD', isActive: true, ownershipPct: 80, method: 'Full', importId: 'imp-1',
  lineCount: 8, totalDebit: 1862.5, totalCredit: 1862.5, fileName: 'tb-anak.csv', notes: null, importedAt: '2026-11-18T02:00:00.000Z',
  importedByName: 'Admin', unmappedCount: 2, icLineCount: 2,
};

const KB_SCRAP = {
  id: 'scr-1', entryNumber: 'KBS-202611-0001', date: '2026-11-19', kind: 'Generate', source: 'Damaged', status: 'Posted', warehouseId: WH.id,
  warehouseName: WH.name, productionRunNumber: null, offsetAccountNumber: '6.38', offsetAccountName: 'Selisih Persediaan', notes: 'Gabah basah',
  cancelReason: null, createdByName: 'Admin', createdAt: '2026-11-19T02:00:00.000Z', cancelledByName: null, cancelledAt: null, customsDocument: null,
  lineCount: 1, items: 'Sekam', totalQty: 8,
};

const PICK = {
  id: 'pl-9', pickNumber: 'PL-202611-0001', date: '2026-11-17', status: 'Open', warehouseId: WH.id, warehouseName: WH.name, salesOrderId: 'so-1',
  soNumber: 'PSN-202611-0001', customerName: 'PT Pelanggan Uji', notes: null, deliveryOrderId: null, doNumber: null, doStatus: null, pickedAt: null,
  pickedByName: null, cancelReason: null, createdAt: '2026-11-17T01:00:00.000Z', createdByName: 'Admin', lineCount: 1,
};

/** Respons tiruan per endpoint GET; yang tidak terdaftar menjawab daftar kosong berhalaman dan dicatat. */
const PLAN_ROW = {
  key: 'sch-1', slotId: 'sch-1', explicit: true, salesOrderId: 'so-1', soNumber: 'PSN-202611-0001', soDate: '2026-11-01', customerRefNo: 'PO-77',
  partyId: 'c1', partyName: 'PT Pelanggan Uji', salesOrderItemId: 'soi-1', inventoryItemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg',
  plannedDate: '2026-11-18', quantity: 40, delivered: 10, remaining: 30, status: 'Overdue', partial: true, daysLate: 3, onHand: 5, shortage: 25,
  notes: 'Truk pagi',
};
const PLAN = {
  ...page([PLAN_ROW, { ...PLAN_ROW, key: 'soi-2:default', slotId: null, explicit: false, salesOrderItemId: 'soi-2', inventoryItemId: null, itemCode: null,
    itemName: 'Karung', unit: 'pcs', plannedDate: null, status: 'Unscheduled', partial: false, daysLate: 0, onHand: null, shortage: null, delivered: 0,
    remaining: 100, quantity: 100, notes: null }]),
  asOf: '2026-11-21',
  summary: { overdue: { rows: 1, orders: 1 }, dueToday: { rows: 0, orders: 0 }, soon: { rows: 0, orders: 0 }, upcoming: { rows: 0, orders: 0 },
    unscheduled: { rows: 1, orders: 1 }, short: { rows: 1 } },
};
const PERF_TALLY = { rows: 4, onTime: 2, late: 1, openLate: 1, notDue: 0, onTimePct: 50, avgDaysLate: 2.5 };
const PERF = {
  from: '2026-09-01', to: '2026-11-21', toleranceDays: 0, asOf: '2026-11-21', totals: PERF_TALLY,
  byCustomer: [{ partyId: 'c1', partyName: 'PT Pelanggan Uji', ...PERF_TALLY }], byMonth: [{ month: '2026-11', ...PERF_TALLY }],
  lateRows: [
    { key: 'sch-1', salesOrderId: 'so-1', soNumber: 'PSN-202611-0001', partyName: 'PT Pelanggan Uji', itemName: ITEM.name, unit: 'kg',
      plannedDate: '2026-11-18', quantity: 40, delivered: 10, completedOn: null, completedBy: null, daysLate: 3, outcome: 'OpenLate' },
    { key: 'sch-0', salesOrderId: 'so-1', soNumber: 'PSN-202611-0001', partyName: 'PT Pelanggan Uji', itemName: ITEM.name, unit: 'kg',
      plannedDate: '2026-11-10', quantity: 40, delivered: 40, completedOn: '2026-11-12', completedBy: 'SJ-202611-0003', daysLate: 2, outcome: 'Late' },
  ],
  lateRowCount: 2,
};
const SLOT = { notes: null, partial: false, completedOn: null, completedBy: null, daysLate: 0, onTime: null };
const ORDER_SCHEDULE = {
  salesOrderId: 'so-1', soNumber: 'PSN-202611-0001', status: 'PartiallyDelivered', soDate: '2026-11-01', expectedDelivery: '2026-11-18',
  asOf: '2026-11-21', editable: true, reasonRequired: true,
  lines: [
    { salesOrderItemId: 'soi-1', itemName: ITEM.name, itemCode: ITEM.code, unit: 'kg', quantity: 100, delivered: 50, explicit: true, slots: [
      { ...SLOT, id: 'sch-0', date: '2026-11-10', quantity: 40, delivered: 40, remaining: 0, status: 'Delivered', completedOn: '2026-11-12',
        completedBy: 'SJ-202611-0003', daysLate: 2, onTime: false },
      { ...SLOT, id: 'sch-1', date: '2026-11-18', quantity: 40, notes: 'Truk pagi', delivered: 10, remaining: 30, status: 'Overdue', partial: true, daysLate: 3 },
      { ...SLOT, id: 'sch-2', date: '2026-12-02', quantity: 20, delivered: 0, remaining: 20, status: 'Upcoming' },
    ] },
    { salesOrderItemId: 'soi-2', itemName: 'Karung', itemCode: null, unit: 'pcs', quantity: 100, delivered: 0, explicit: false, slots: [
      { ...SLOT, id: null, date: '2026-11-18', quantity: 100, delivered: 0, remaining: 100, status: 'Overdue', daysLate: 3 },
    ] },
  ],
  logs: [{ id: 'log-1', createdAt: '2026-11-15T03:00:00.000Z', changedBy: 'Admin', reason: 'Permintaan pelanggan', changes: [
    { salesOrderItemId: 'soi-1', itemName: ITEM.name, unit: 'kg', before: null,
      after: [{ date: '2026-11-10', quantity: 40 }, { date: '2026-11-18', quantity: 40 }, { date: '2026-12-02', quantity: 20 }] },
  ] }],
};

const PERMIT_ROW = {
  id: 'ptw-1', permitNumber: 'PTW-202611-0001', status: 'Draft', expired: false, title: 'Las ulang flange pompa P-101', location: 'Area pompa',
  workTypes: ['HOT_WORK', 'ELECTRICAL'], workOrderId: 'wo-1', workOrderCode: 'WO-2026-0007', workOrderStatus: 'ASSIGNED', assetId: 'as-1',
  assetCode: 'PMP-101', assetName: 'Pompa P-101', validFrom: '2026-11-21T01:00:00.000Z', validTo: '2026-11-21T09:00:00.000Z',
  receiverName: 'Budi (CV Las Jaya)', contractor: 'CV Las Jaya', isolationCount: 2, isolationsInPlace: 1, createdAt: '2026-11-21T00:30:00.000Z',
};
const PERMIT_DETAIL = {
  ...PERMIT_ROW, workOrderTitle: 'Ganti seal pompa', hazards: 'Sisa amonia di pipa', notes: null, crewCount: 3, receiverUserId: null, receiverUserName: null,
  issuedByName: null, issuedAt: null, suspendedAt: null, suspendReason: null, handedBackAt: null, handedBackByName: null, handbackNotes: null,
  closedAt: null, closedByName: null, cancelledAt: null, cancelledByName: null, cancelReason: null, createdByName: 'Admin', gasRequired: true,
  gasValidHours: 4, maxValidDays: 7,
  checks: [
    { id: 'c1', label: 'Seluruh pekerja sudah menerima penjelasan bahaya dan langkah aman (safety briefing)', workType: 'COMMON', required: true,
      confirmed: true, confirmedAt: '2026-11-21T00:40:00.000Z', confirmedByName: 'Admin' },
    { id: 'c2', label: 'Alat pemadam api ringan (APAR) siap di lokasi', workType: 'HOT_WORK', required: true, confirmed: false, confirmedAt: null,
      confirmedByName: null },
  ],
  isolations: [
    { id: 'i1', point: 'MCC-3 breaker pompa P-101', energyType: 'Electrical', method: 'Breaker OFF + gembok', lockNumber: 'LOCK-07', state: 'Isolated',
      isolatedAt: '2026-11-21T00:45:00.000Z', isolatedByName: 'Admin', verifiedAt: null, verifiedByName: null, removedAt: null, removedByName: null },
    { id: 'i2', point: 'Valve suction V-12', energyType: 'Hydraulic', method: null, lockNumber: null, state: 'Planned', isolatedAt: null,
      isolatedByName: null, verifiedAt: null, verifiedByName: null, removedAt: null, removedByName: null },
  ],
  gasTests: [{ id: 'g1', testedAt: '2026-11-21T00:50:00.000Z', o2Pct: 18, lelPct: 0, h2sPpm: 0, coPpm: 0, passed: false, notes: null, testedByName: 'Admin' }],
  events: [{ id: 'e1', event: 'Created', notes: null, actorName: 'Admin', createdAt: '2026-11-21T00:30:00.000Z' }],
  issueBlockers: ['1 langkah pengamanan wajib belum diperiksa.', 'Titik isolasi MCC-3 breaker pompa P-101 belum diverifikasi energi nol.',
    'Uji gas terakhir gagal; perbaiki kondisi lalu uji ulang.'],
  closeBlockers: ['Titik isolasi MCC-3 breaker pompa P-101 belum dilepas.'],
};
const CONDITION_POINT = {
  id: 'cp-1', assetId: 'as-1', assetCode: 'PMP-101', assetName: 'Pompa P-101', name: 'Getaran bearing motor', parameter: 'Vibration', unit: 'mm/s',
  warningLow: null, warningHigh: 4.5, alarmLow: null, alarmHigh: 7.1, intervalDays: 7, autoWorkOrder: true, woPriority: 'URGENT', isActive: true,
  notes: null, lastValue: 7.5, lastStatus: 'Alarm', lastAt: '2026-11-21T02:00:00.000Z', nextDue: '2026-11-28T02:00:00.000Z', overdue: false,
  readingCount: 3, openWorkOrder: { id: 'wo-9', code: 'WO-2026-0009', status: 'OPEN' },
  trend: [{ value: 2.1, status: 'Normal', at: '2026-11-18T02:00:00.000Z' }, { value: 5, status: 'Warning', at: '2026-11-19T02:00:00.000Z' },
    { value: 7.5, status: 'Alarm', at: '2026-11-21T02:00:00.000Z' }],
};
const CONDITION_DETAIL = {
  ...CONDITION_POINT,
  readings: [
    { id: 'r3', value: 7.5, status: 'Alarm', notes: 'Bunyi kasar', readingAt: '2026-11-21T02:00:00.000Z', workOrderId: 'wo-9', workOrderCode: 'WO-2026-0009',
      workOrderStatus: 'OPEN', createdByName: 'Admin' },
    { id: 'r2', value: 5, status: 'Warning', notes: null, readingAt: '2026-11-19T02:00:00.000Z', workOrderId: null, workOrderCode: null, workOrderStatus: null,
      createdByName: 'Admin' },
    { id: 'r1', value: 2.1, status: 'Normal', notes: null, readingAt: '2026-11-18T02:00:00.000Z', workOrderId: null, workOrderCode: null, workOrderStatus: null,
      createdByName: 'Admin' },
  ],
};

const KTR_ROW = {
  id: 'ktr-1', contractNumber: 'KTR-202611-0001', kind: 'Work', partyId: 'sub-1', partyName: 'CV Subkon Pondasi', title: 'Pondasi gudang B',
  referenceNo: 'SPK/017', startDate: '2026-10-01', endDate: '2026-12-10', status: 'Active', expired: false, daysLeft: 18, expiringSoon: true,
  contractValue: 40000000, usedValue: 11000000, usagePct: 27.5, retentionBalance: 550000,
};
const KTR_SUPPLY_ROW = {
  ...KTR_ROW, id: 'ktr-2', contractNumber: 'KTR-202611-0002', kind: 'Supply', partyId: 'sup-1', partyName: 'PT Tani Makmur', title: 'Pasokan gabah musim 2027',
  referenceNo: null, endDate: '2027-06-30', daysLeft: 220, expiringSoon: false, contractValue: 25000000, usedValue: 6500000, usagePct: 26, retentionBalance: 0,
};
const KTR_BASE_DETAIL = {
  valueCap: null, paymentTermDays: 14, retentionPct: 5, taxPct: 11, pphPct: 2, notes: null, expenseAccountId: 'acc-exp', expenseAccountNumber: '6.20',
  expenseAccountName: 'Beban Subkontrak', retentionAccountId: 'acc-ret', retentionAccountNumber: '2.2.9', retentionAccountName: 'Hutang Retensi',
  activatedAt: '2026-10-01T02:00:00.000Z', activatedByName: 'Admin', closedAt: null, closedByName: null, terminatedAt: null, terminatedByName: null,
  terminationReason: null, createdByName: 'Admin', createdAt: '2026-09-30T02:00:00.000Z', purchaseOrders: [], certificates: [], retentionReleases: [],
};
const KTR_WORK_DETAIL = {
  ...KTR_ROW, ...KTR_BASE_DETAIL,
  lines: [
    { id: 'bl-1', lineNo: 1, inventoryItemId: null, serviceItemId: null, itemCode: null, description: 'Galian tanah', unit: 'm3', quantity: 200, rate: 50000,
      amount: 10000000, accountId: null, accountNumber: null, accountName: null, notes: null, certifiedQty: 100, certifiedAmount: 5000000, progressPct: 50 },
    { id: 'bl-2', lineNo: 2, inventoryItemId: null, serviceItemId: null, itemCode: null, description: 'Pondasi batu kali', unit: 'm3', quantity: 100, rate: 300000,
      amount: 30000000, accountId: null, accountNumber: null, accountName: null, notes: null, certifiedQty: 20, certifiedAmount: 6000000, progressPct: 20 },
  ],
  totals: { contractValue: 40000000, orderedValue: 0, capRemaining: null, certifiedGross: 11000000, retentionHeld: 550000, retentionReleased: 0,
    retentionBalance: 550000 },
  certificates: [
    { id: 'bap-2', certNumber: 'BAP-202611-0002', seq: 2, certDate: '2026-11-20', status: 'Draft', grossToDate: 16000000, grossAmount: 5000000,
      retentionAmount: 250000, invoiceId: null, invoiceNumber: null, invoiceStatus: null, invoiceTotal: null, invoiceOutstanding: null },
    { id: 'bap-1', certNumber: 'BAP-202611-0001', seq: 1, certDate: '2026-11-05', status: 'Certified', grossToDate: 11000000, grossAmount: 11000000,
      retentionAmount: 550000, invoiceId: 'pi-9', invoiceNumber: 'PI-202611-0009', invoiceStatus: 'Submitted', invoiceTotal: 11440000, invoiceOutstanding: 11440000 },
  ],
  amendments: [{ id: 'am-1', seq: 1, reason: 'Tambah volume pondasi', valueBefore: 37000000, valueAfter: 40000000, createdByName: 'Admin',
    createdAt: '2026-11-10T02:00:00.000Z', changes: [{ type: 'Changed', before: { description: 'Pondasi batu kali', unit: 'm3', quantity: 90, rate: 300000 },
      after: { description: 'Pondasi batu kali', unit: 'm3', quantity: 100, rate: 300000 } }] }],
};
const KTR_SUPPLY_DETAIL = {
  ...KTR_SUPPLY_ROW, ...KTR_BASE_DETAIL, valueCap: 25000000, retentionPct: 0, pphPct: 0, expenseAccountId: null, expenseAccountNumber: null,
  expenseAccountName: null, retentionAccountId: null, retentionAccountNumber: null, retentionAccountName: null,
  lines: [
    { id: 'sl-1', lineNo: 1, inventoryItemId: 'gabah', serviceItemId: null, itemCode: 'GBH', description: 'Gabah kering giling', unit: 'kg', quantity: 1000,
      rate: 10000, amount: 10000000, accountId: null, accountNumber: null, accountName: null, notes: null, orderedQty: 600, orderedValue: 6000000, remainingQty: 400 },
    { id: 'sl-2', lineNo: 2, inventoryItemId: null, serviceItemId: null, itemCode: null, description: 'Karung goni', unit: 'pcs', quantity: null, rate: 5000,
      amount: null, accountId: null, accountNumber: null, accountName: null, notes: null, orderedQty: 100, orderedValue: 500000, remainingQty: null },
  ],
  totals: { contractValue: 25000000, orderedValue: 6500000, capRemaining: 18500000, certifiedGross: 0, retentionHeld: 0, retentionReleased: 0, retentionBalance: 0 },
  purchaseOrders: [{ id: 'po-7', poNumber: 'PO-202611-0007', date: '2026-11-12', status: 'Submitted', approvalStatus: null, closedAt: null, amount: 6500000 }],
  amendments: [],
};
const KTR_CERT_DRAFT = {
  ...KTR_WORK_DETAIL.certificates[0], previousGross: 11000000, notes: 'Opname minggu ke-3', certifiedAt: null, certifiedByName: null, cancelledAt: null,
  cancelledByName: null, cancelReason: null, createdByName: 'Admin',
  lines: [
    { contractLineId: 'bl-1', lineNo: 1, description: 'Galian tanah', unit: 'm3', quantity: 200, rate: 50000, qtyToDate: 200, progressPct: 100,
      amountToDate: 10000000, previousAmount: 5000000, amount: 5000000 },
    { contractLineId: 'bl-2', lineNo: 2, description: 'Pondasi batu kali', unit: 'm3', quantity: 100, rate: 300000, qtyToDate: 20, progressPct: 20,
      amountToDate: 6000000, previousAmount: 6000000, amount: 0 },
  ],
};

const PRJ_METRICS = {
  contractValue: 100000000, budgetCost: 75000000, actualCost: 21000000, committedCost: 20000000, remainingBudget: 34000000, eac: 75000000,
  costPct: 28, progressPct: 18, earnedValue: 13500000, cpi: 0.64, billed: 20000000, pocPct: 28, earnedRevenue: 28000000, overUnderBilling: -8000000,
  marginToDate: 7000000, forecastMargin: 25000000, forecastMarginPct: 25, overBudget: false, forecastOverrun: false,
};
const PRJ_ROW = {
  ...PRJ_METRICS, id: 'prj-1', projectNumber: 'PRJ-202611-0001', name: 'Gudang beku Cikarang', customerId: 'cust-1', customerName: 'PT Pemilik Gedung',
  managerUserId: 'u1', managerName: 'Admin', startDate: '2026-10-01', endDate: '2027-03-31', status: 'Active', late: false, daysLeft: 120,
};
const BY_CAT = (o: Record<string, number>) => ({ Material: 0, Labor: 0, Subcontract: 0, Equipment: 0, Overhead: 0, Other: 0, ...o });
const PRJ_DETAIL = {
  ...PRJ_ROW, revenueAccountId: 'acc-rev', revenueAccountNumber: '4.2', revenueAccountName: 'Pendapatan Jasa', taxPct: 11, pphPct: 0,
  paymentTermDays: 30, description: null, activatedAt: '2026-10-01T02:00:00.000Z', activatedByName: 'Admin', completedAt: null, completedByName: null,
  closedAt: null, closedByName: null, cancelledAt: null, cancelledByName: null, cancelReason: null, createdByName: 'Admin',
  createdAt: '2026-09-30T02:00:00.000Z', taggedLines: 3, canManage: true, canInvoice: true,
  activities: [
    { id: 'pa-1', code: '1', name: 'Pekerjaan tanah', plannedStart: '2026-10-01', plannedEnd: '2026-11-15', progressPct: 50, progressUpdatedAt: null,
      progressUpdatedByName: null, notes: null, late: true, budget: BY_CAT({ Labor: 10000000, Equipment: 5000000 }), budgetTotal: 15000000,
      actual: BY_CAT({ Labor: 16000000 }), actualTotal: 16000000, committed: 0, remaining: -1000000, costPct: 106.7, overBudget: true },
    { id: 'pa-2', code: '2', name: 'Struktur', plannedStart: '2026-11-01', plannedEnd: '2027-02-28', progressPct: 10, progressUpdatedAt: null,
      progressUpdatedByName: null, notes: null, late: false, budget: BY_CAT({ Material: 40000000, Subcontract: 20000000 }), budgetTotal: 60000000,
      actual: BY_CAT({ Subcontract: 5000000 }), actualTotal: 5000000, committed: 20000000, remaining: 35000000, costPct: 8.3, overBudget: false },
  ],
  unassignedActual: BY_CAT({}), unassignedActualTotal: 0, unassignedCommitted: 0,
  categories: [
    { category: 'Material', budget: 40000000, actual: 0 }, { category: 'Labor', budget: 10000000, actual: 16000000 },
    { category: 'Subcontract', budget: 20000000, actual: 5000000 }, { category: 'Equipment', budget: 5000000, actual: 0 },
    { category: 'Overhead', budget: 0, actual: 0 }, { category: 'Other', budget: 0, actual: 0 },
  ],
  monthly: [{ period: '2026-11', cost: 21000000, revenue: 20000000 }],
  contracts: [{ id: 'ktr-1', contractNumber: 'KTR-202611-0001', kind: 'Work', title: 'Subkon struktur', status: 'Active', partyName: 'CV Subkon',
    activityId: 'pa-2', activityCode: '2', contractValue: 25000000, certifiedGross: 5000000, committed: 20000000 }],
  milestones: [
    { id: 'ms-1', seq: 1, name: 'Uang muka 20%', plannedDate: '2026-10-05', amount: 20000000, notes: null, activityId: null, activityCode: null,
      activityName: null, status: 'Invoiced', overdue: false, salesInvoiceId: 'si-1', invoiceNumber: 'SI-202610-0003', invoiceStatus: 'Submitted',
      invoiceTotal: 22200000, invoiceOutstanding: 22200000, invoicedAt: '2026-10-05T02:00:00.000Z', invoicedByName: 'Admin' },
    { id: 'ms-2', seq: 2, name: 'Termin struktur 50%', plannedDate: '2026-11-20', amount: 30000000, notes: null, activityId: 'pa-2', activityCode: '2',
      activityName: 'Struktur', status: 'Planned', overdue: true, salesInvoiceId: null, invoiceNumber: null, invoiceStatus: null, invoiceTotal: null,
      invoiceOutstanding: null, invoicedAt: null, invoicedByName: null },
  ],
};
const PRJ_LINE = {
  id: 'jl-1', entryNumber: 'JV-PI-202611-0007', date: '2026-11-10', narration: 'Pembelian', description: 'Upah mandor', accountId: 'acc-6',
  accountNumber: '6.4', accountName: 'Beban Gaji, Upah & Honorer', rootType: 'EXPENSE', debit: 16000000, credit: 0, amount: 16000000,
  projectId: 'prj-1', projectNumber: 'PRJ-202611-0001', projectName: 'Gudang beku Cikarang', projectStatus: 'Active', activityId: 'pa-1',
  activityCode: '1', activityName: 'Pekerjaan tanah', category: 'Labor', source: 'Bulk',
};

const DOC_ROW = {
  id: 'doc-1', docNumber: 'SOP-GDG-001', title: 'Penerimaan gabah', docClass: 'SOP', department: 'Gudang', status: 'Active', ownerUserId: 'u2',
  ownerName: 'Kepala Gudang', releasedRevision: 'A', releasedEffectiveDate: '2026-06-01', releasedAt: '2026-06-01T02:00:00.000Z',
  openRevisionId: 'rev-b', openRevision: 'B', openStatus: 'InReview', nextReviewDate: '2026-11-30', reviewDue: true, linkCount: 1, awaitingMe: true,
};
const DOC_FILE = { id: 'f-1', fileName: 'SOP-GDG-001-B.pdf', fileSize: 245760, mimeType: 'application/pdf', uploadedAt: '2026-12-01T02:00:00.000Z',
  uploadedByName: 'Kepala Gudang' };
const DOC_DETAIL = {
  ...DOC_ROW, description: null, revisionScheme: 'Letter', reviewIntervalMonths: 12, createdByName: 'Kepala Gudang', createdAt: '2026-05-20T02:00:00.000Z',
  obsoletedAt: null, obsoletedByName: null, obsoleteReason: null, lastReviewedAt: null, lastReviewedByName: null, canRelease: true, canEdit: true, me: 'u1',
  revisions: [
    { id: 'rev-b', seq: 2, revision: 'B', status: 'InReview', changeSummary: 'Tambah langkah sampling kadar air', reviewRound: 2, effectiveDate: null,
      submittedAt: '2026-12-02T02:00:00.000Z', submittedById: 'u2', submittedByName: 'Kepala Gudang', approvedAt: null, releasedAt: null, releasedByName: null,
      supersededAt: null, createdById: 'u2', createdByName: 'Kepala Gudang', createdAt: '2026-12-01T02:00:00.000Z', files: [DOC_FILE],
      reviews: [
        { id: 'rv-3', round: 2, reviewerUserId: 'u1', reviewerName: 'Admin', decision: 'Pending', note: null, decidedAt: null },
        { id: 'rv-4', round: 2, reviewerUserId: 'u3', reviewerName: 'QA', decision: 'Approved', note: null, decidedAt: '2026-12-02T05:00:00.000Z' },
        { id: 'rv-1', round: 1, reviewerUserId: 'u3', reviewerName: 'QA', decision: 'Rejected', note: 'Batas kadar air belum ada', decidedAt: '2026-12-01T05:00:00.000Z' },
      ] },
    { id: 'rev-a', seq: 1, revision: 'A', status: 'Released', changeSummary: null, reviewRound: 1, effectiveDate: '2026-06-01', submittedAt: null,
      submittedById: 'u2', submittedByName: 'Kepala Gudang', approvedAt: null, releasedAt: '2026-06-01T02:00:00.000Z', releasedByName: 'Admin', supersededAt: null,
      createdById: 'u2', createdByName: 'Kepala Gudang', createdAt: '2026-05-20T02:00:00.000Z', files: [{ ...DOC_FILE, id: 'f-0', fileName: 'SOP-GDG-001-A.pdf' }],
      reviews: [] },
  ],
  links: [{ id: 'lk-1', objectType: 'InventoryItem', objectId: ITEM.id, objectCode: ITEM.code, objectName: ITEM.name, notes: null }],
};

const FIXTURES: Array<[RegExp, (url: URL) => JsonBodyType]> = [
  [/^\/barcodes\/labels$/, () => page([{ id: ITEM.id, title: ITEM.code, subtitle: ITEM.name, detail: ITEM.unit, expiryDate: null, payload: 'NVX1:I:item-1' }])],
  [/^\/barcodes\/items$/, () => page([{ id: 'bc-1', itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: ITEM.unit, barcode: 'PACK', label: 'Dus', packQty: 5 }])],
  [/^\/barcodes\/resolve$/, () => ({ code: 'A-01', isLabel: false, matches: [
    { type: 'bin', id: 'bin-1', code: 'A-01', name: null, warehouseId: WH.id, warehouseName: WH.name, isActive: true },
  ] })],
  [/^\/barcodes\/stock$/, () => ({ warehouses: [], locations: [
    { itemId: ITEM.id, itemName: ITEM.name, itemCode: ITEM.code, warehouseId: WH.id, warehouseName: WH.name, unit: ITEM.unit,
      binId: 'bin-1', binCode: 'A-01', quantity: '10', lotId: null, lotNumber: null, expiryDate: null },
  ] })],
  [/^\/documents\/reviewer-options$/, () => [{ id: 'u3', name: 'QA', username: 'qa' }, { id: 'u2', name: 'Kepala Gudang', username: 'kagud' }]],
  [/^\/documents\/link-options$/, () => [{ id: ITEM.id, code: ITEM.code, name: ITEM.name }]],
  [/^\/documents\/doc-1$/, () => DOC_DETAIL],
  [/^\/documents$/, () => ({ ...page([DOC_ROW, { ...DOC_ROW, id: 'doc-2', docNumber: 'DOK-202612-0001', title: 'Formulir QC', docClass: 'Form',
    releasedRevision: null, releasedEffectiveDate: null, releasedAt: null, openRevision: 'A', openRevisionId: 'rev-x', openStatus: 'Draft',
    reviewDue: false, nextReviewDate: null, awaitingMe: false }]), summary: { released: 1, draft: 1, inReview: 1, approved: 0, reviewDue: 1, awaitingMe: 1 } })],
  [/\/projects\/category-rules$/, () => [{ accountId: 'acc-6', accountNumber: '6.4', accountName: 'Beban Gaji, Upah & Honorer', category: 'Labor' }]],
  [/\/projects\/options$/, () => [{ id: 'prj-1', projectNumber: 'PRJ-202611-0001', name: 'Gudang beku Cikarang', status: 'Active', customerName: null,
    activities: [{ id: 'pa-1', code: '1', name: 'Pekerjaan tanah' }] }]],
  [/\/projects\/lines$/, (url) => (url.searchParams.get('status') === 'untagged'
    ? { ...page([{ ...PRJ_LINE, id: 'jl-9', entryNumber: 'JV-PAY-202611-0002', projectId: null, projectNumber: null, projectName: null, projectStatus: null,
      activityId: null, activityCode: null, activityName: null, category: null, source: null }]), totalCost: 4500000, totalRevenue: 0 }
    : { ...page([PRJ_LINE]), totalCost: 21000000, totalRevenue: 20000000 })],
  [/\/projects\/prj-1$/, () => PRJ_DETAIL],
  [/\/projects$/, () => ({ ...page([PRJ_ROW, { ...PRJ_ROW, id: 'prj-2', projectNumber: 'PRJ-202611-0002', name: 'Renovasi kantor', status: 'Planned',
    forecastOverrun: true, eac: 90000000 }]), summary: { planned: 1, active: 1, completed: 0, late: 0, overBudget: 1, contractValue: 100000000,
    underBilled: 8000000 } })],
  [/\/purchase-contracts\/settings$/, () => ({ retentionAccountId: 'acc-ret', retentionAccountNumber: '2.2.9', retentionAccountName: 'Hutang Retensi', canManage: true })],
  [/\/purchase-contracts\/ktr-1\/certificates\/bap-2$/, () => KTR_CERT_DRAFT],
  [/\/purchase-contracts\/ktr-1$/, () => KTR_WORK_DETAIL],
  [/\/purchase-contracts\/ktr-2$/, () => KTR_SUPPLY_DETAIL],
  [/\/purchase-contracts$/, () => ({ ...page([KTR_ROW, KTR_SUPPLY_ROW]),
    summary: { draft: 0, active: 2, expiring: 1, expired: 0, activeValue: 65000000, retentionBalance: 550000 } })],
  [/\/ga\/maintenance\/permits\/work-orders\/[^/]+$/, () => ({ workOrderId: 'wo-1', required: true, permits: [PERMIT_ROW], startAllowed: false,
    startBlocker: 'Work order belum bisa dimulai: izin kerja PTW-202611-0001 belum terbit.' })],
  [/\/ga\/maintenance\/permits\/ptw-1$/, () => PERMIT_DETAIL],
  [/\/ga\/maintenance\/permits$/, () => ({ ...page([PERMIT_ROW, { ...PERMIT_ROW, id: 'ptw-2', permitNumber: 'PTW-202611-0002', status: 'Issued',
    expired: true, isolationsInPlace: 0, isolationCount: 0 }]), summary: { draft: 1, active: 0, expired: 1, suspended: 0, handedBack: 0, isolationsInPlace: 1 } })],
  [/\/ga\/maintenance\/condition\/points\/cp-1$/, () => CONDITION_DETAIL],
  [/\/ga\/maintenance\/condition\/points$/, () => ({ ...page([CONDITION_POINT]), summary: { alarm: 1, warning: 0, normal: 0, noReading: 0, overdue: 0 } })],
  [/\/ga\/assets$/, () => [{ id: 'as-1', code: 'PMP-101', name: 'Pompa P-101' }]],
  [/\/delivery-schedule\/performance$/, () => PERF],
  [/\/delivery-schedule$/, () => PLAN],
  [/\/sales-orders\/so-1\/schedule$/, () => ORDER_SCHEDULE],
  [/\/warehouses$/, () => [WH]],
  [/\/inventory\/items$/, () => ({ data: [ITEM] })],
  [/\/inventory\/production-processes$/, () => ({ data: [{ id: 'p1', name: 'Huller', isActive: true }] })],
  [/\/coa\/flat$/, () => [{ id: 'acc-1', accountNumber: '2.2.2', name: 'Utang PPh', isActive: true }]],
  // Pajak
  [/\/taxation\/company$/, () => ({ isPkp: true, npwp: '0123456789012345', nitku: '0123456789012345000000', npwp16: null, nitku22: null,
    taxName: 'PT Uji Pajak', taxAddress: 'Jl. Uji 1', vatRate: 11, separatePurchaseTax: true, issues: [] })],
  [/\/taxation\/withholding-codes$/, () => [{ id: 'w1', code: '24-104-01', name: 'Jasa teknik', article: 'PPh 23', rate: 2, payableAccountId: 'acc-1',
    payableAccountNumber: '2.2.2', payableAccountName: 'Utang PPh', isActive: true }]],
  [/\/taxation\/invoices-out$/, () => ({ ...page([]), summary: { total: 0, draft: 0, exported: 0, approved: 0, dpp: 0, vat: 0 } })],
  [/\/taxation\/invoices-in$/, () => ({ ...page([]), summary: { total: 0, pending: 0, pendingVat: 0, credited: 0, vat: 0 } })],
  [/\/taxation\/withholdings$/, () => ({ ...page([]), summary: { total: 0, taxBase: 0, amount: 0, open: 0, byArticle: [] } })],
  [/\/taxation\/vat-settlements\/preview$/, (url) => ({ period: url.searchParams.get('period'), periodLabel: 'Oktober 2026', outputVat: 1100000, outputCount: 1,
    outputDpp: 10000000, inputVat: 550000, inputCount: 1, inputDpp: 5000000, net: 550000, carriedOverpayment: 0, payable: 550000, missingFakturCount: 0,
    missingFakturVat: 0, unapprovedCount: 0, pendingInputCount: 0, pendingInputVat: 0, glOutput: 1100000, glInput: 550000, glSettlement: 0, settlement: null,
    warnings: [] })],
  [/\/taxation\/recap$/, (url) => ({ period: url.searchParams.get('period'), periodLabel: 'Oktober 2026', outputs: [], inputs: [], withholdings: [],
    withholdingByArticle: [] })],
  [/\/taxation\/vat-settlements$/, () => []],
  [/\/taxation\/unit-codes$/, () => ({ data: [{ unit: 'kg', unitCode: 'UM.0003' }], unmapped: [] })],
  [/\/taxation\/pph-rules$/, () => page([
    { id: 'pr-1', partyId: 's1', partyName: 'PT Pemasok Sewa', itemId: 'item-1', itemCode: 'BRS', itemName: 'Sewa forklift', unit: 'unit',
      pphCodeId: 'w1', pphCode: '24-104-01', pphName: 'Jasa teknik', article: 'PPh23', codeRate: 2, codeActive: true, rateOverride: 4,
      notes: 'Tanpa NPWP', updatedAt: '2026-11-20T01:00:00.000Z', updatedByName: 'Admin', exempt: false, rate: 4 },
    { id: 'pr-2', partyId: 's1', partyName: 'PT Pemasok Sewa', itemId: 'item-2', itemCode: 'SPR', itemName: 'Suku cadang', unit: 'pcs',
      pphCodeId: null, pphCode: null, pphName: null, article: null, codeRate: null, codeActive: null, rateOverride: null, notes: null,
      updatedAt: '2026-11-20T01:00:00.000Z', updatedByName: 'Admin', exempt: true, rate: 0 }])],
  // Kawasan Berikat
  [/\/bonded\/settings$/, () => ({ isEnabled: true, operatorName: 'PT Uji Berikat', licenseNumber: 'KEP-1', licenseDate: '2026-01-01', customsOffice: 'KPPBC',
    startDate: '2026-11-01', allWarehousesBonded: true, warehouses: [{ id: WH.id, code: WH.code, name: WH.name, isActive: true, isBonded: true }],
    unclassifiedItems: 0 })],
  [/\/bonded\/document-types$/, () => [{ id: 'dt1', code: 'BC 2.3', direction: 'In', name: 'Impor ke TPB', isActive: true, sortOrder: 1, usedCount: 0 }]],
  [/\/bonded\/reports\/check$/, () => ({ since: '2026-11-01', enabled: true, receipts: [], deliveries: [], movements: [], unclassifiedItems: [],
    scraps: [{ sourceId: 'scr-2', number: 'KBS-202611-0002', date: '2026-11-19T00:00:00.000Z', source: 'Destruction', lineCount: 1 }],
    summary: { receipts: 0, deliveries: 0, movements: 0, scraps: 1, unclassifiedItems: 0, total: 1 } })],
  [/\/bonded\/scrap\/summary$/, () => ({ startDate: '2026-11-01', endDate: '2026-11-20', totals: {}, data: [
    { itemId: 'sc-1', itemCode: 'SCR', itemName: 'Sekam', unit: 'kg', hsCode: '1213.00.00', fromProductionEntry: 0, fromDamaged: 8, fromProcess: 0,
      fromProductionRun: 40, otherIn: 0, destroyed: 6, sold: 20, otherOut: 0, closing: 22 }] })],
  [/\/bonded\/scrap\/scr-1$/, () => ({ ...KB_SCRAP, lines: [{ lineNo: 1, scrapItemId: 'sc-1', scrapItemCode: 'SCR', scrapItemName: 'Sekam', unit: 'kg',
    hsCode: '1213.00.00', quantity: 8, unitValue: 2000, sourceItemId: 'gabah', sourceItemCode: 'GBH', sourceItemName: 'Gabah', sourceUnit: 'kg',
    sourceQuantity: 10, reason: 'Basah', scrapMovementNumber: 'SM-202611-0201', scrapValue: 16000, sourceMovementNumber: 'SM-202611-0200',
    sourceValue: 100000 }] })],
  [/\/bonded\/scrap$/, () => page([KB_SCRAP, { ...KB_SCRAP, id: 'scr-2', entryNumber: 'KBS-202611-0002', kind: 'Dispose', source: 'Destruction',
    offsetAccountNumber: '6.38', offsetAccountName: 'Selisih Persediaan', customsDocument: null, totalQty: 6 }])],
  [/\/bonded\/items$/, () => page([{ id: 'sc-1', code: 'SCR', name: 'Sekam', unit: 'kg', itemCategory: null, kbCategory: 'BarangSisa', hsCode: null,
    currentStock: 22 }])],
  [/\/bonded\/reports\/mutation$/, () => ({ data: [], allWarehousesBonded: true, totals: { items: 0, withDifference: 0 } })],
  // Permintaan Pembelian
  [/\/pr-approvals\/inbox$/, () => []],
  [/\/pr-approvals\/users$/, () => [{ id: 'u1', fullName: 'Admin', email: 'admin@test.local' }]],
  [/\/pr-approvals\/delegations$/, () => []],
  [/\/approval-matrix\/positions$/, () => [{ id: 'pos-1', code: 'MGR', name: 'Manajer', isActive: true, levelCount: 1,
    members: [{ userId: 'u1', fullName: 'Admin', email: 'admin@test.local', isActive: true }] }]],
  [/\/approval-matrix\/levels$/, () => [{ id: 'lv-1', levelNo: 1, positionId: 'pos-1', positionCode: 'MGR', positionName: 'Manajer', minAmount: 0,
    isActive: true, memberCount: 1 }]],
  // Lot & Rak
  [/\/lot-bin\/settings$/, () => ({ isEnabled: true, startDate: '2026-11-01', expiryWarningDays: 30, trackedItems: 1, binWarehouses: 1 })],
  [/\/lot-bin\/stock$/, () => ({
    data: [{ itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', warehouseId: WH.id, warehouseName: WH.name, binId: 'bin-1', binCode: 'A-01',
      zone: 'Kering', lotId: 'lot-1', lotNumber: 'L-001', mfgDate: '2026-11-01', expiryDate: '2026-12-01', daysLeft: 15, quantity: 60 }],
    unallocated: [{ itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', warehouseId: WH.id, warehouseName: WH.name, stock: 100, allocated: 60,
      unallocated: 40 }],
    warningDays: 30, enabled: true,
  })],
  [/\/lot-bin\/pending$/, () => ({
    data: [{ id: 'mv-1', movementNumber: 'SM-0001', date: '2026-11-16T01:00:00.000Z', movementType: 'In', direction: 'In', itemId: ITEM.id, itemCode: ITEM.code,
      itemName: ITEM.name, unit: 'kg', warehouseId: WH.id, warehouseName: WH.name, quantity: 100, allocated: 0, remaining: 100, referenceType: 'GoodsReceipt',
      referenceId: 'gr-1', referenceNumber: 'STT-0001', partyName: 'PT Pemasok', trackLots: true, trackExpiry: true, hasBins: true }],
    counts: { in: 1, out: 0 }, enabled: true,
  })],
  [/\/lot-bin\/expiry$/, () => ({ days: 30, expired: 0, expiring: 1, data: [{ lotId: 'lot-1', lotNumber: 'L-001', itemId: ITEM.id, itemCode: ITEM.code,
    itemName: ITEM.name, unit: 'kg', expiryDate: '2026-12-01', daysLeft: 15, quantity: 60, locations: 'Gudang Utama / A-01' }] })],
  [/\/lot-bin\/bin-transfers$/, () => [{ id: 't1', transferNumber: 'PRK-0001', date: '2026-11-16T01:00:00.000Z', itemName: ITEM.name, unit: 'kg',
    warehouseName: WH.name, fromBin: 'A-01', toBin: 'A-02', lotNumber: 'L-001', quantity: 10, notes: null, isCancelled: false }]],
  [/\/lot-bin\/bins$/, () => [{ id: 'bin-1', warehouseId: WH.id, warehouseName: WH.name, code: 'A-01', name: null, zone: 'Kering', isActive: true, sortOrder: 0,
    quantity: 60 }]],
  [/\/lot-bin\/lots\/lot-1\/trace$/, () => LOT_TRACE],
  [/\/lot-bin\/movements\/mv-1$/, () => ({
    id: 'mv-1', movementNumber: 'SM-0001', date: '2026-11-16T01:00:00.000Z', movementType: 'In', direction: 'In', itemId: ITEM.id, itemCode: ITEM.code,
    itemName: ITEM.name, unit: 'kg', warehouseId: WH.id, warehouseName: WH.name, quantity: 100, allocated: 0, remaining: 100, referenceType: 'GoodsReceipt',
    referenceId: 'gr-1', referenceNumber: 'STT-0001', partyName: 'PT Pemasok', trackLots: true, trackExpiry: true, hasBins: true, isCancelled: false,
    allocations: [], available: [], lots: [{ id: 'lot-1', lotNumber: 'L-001', expiryDate: '2026-12-01' }], beforeStart: false,
    bins: [{ id: 'bin-1', warehouseId: WH.id, warehouseName: WH.name, code: 'A-01', name: null, zone: 'Kering', isActive: true, sortOrder: 0, quantity: 60 }],
  })],
  [/\/lot-bin\/opening$/, () => ({ stockAtStart: 40, allocated: 0, available: 40, startDate: '2026-11-01', itemName: ITEM.name, unit: 'kg', trackLots: true,
    trackExpiry: true, shelfLifeDays: 180, hasBins: true, rows: [] })],
  [/\/sales-orders$/, () => ({ data: [] })],
  [/\/boms\/options$/, () => []],
  [/\/quality\/movements\/mv-1\/form$/, () => ({
    id: 'mv-1', movementNumber: 'SM-0001', date: '2026-11-16T01:00:00.000Z', stage: 'Receipt', itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg',
    quantity: 100, warehouseId: WH.id, warehouseName: WH.name, referenceType: 'GoodsReceipt', referenceId: 'gr-1', referenceNumber: 'STT-0001',
    partyName: 'PT Pemasok', isCancelled: false, planId: 'plan-1', lots: [], inspectionNumber: null,
    plan: { id: 'plan-1', itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', stage: 'Receipt', name: null, sampleNote: '3 titik per truk',
      isActive: true, paramCount: 2, updatedAt: '2026-11-16T01:00:00.000Z', params: [
        { id: 'pa1', sortOrder: 0, name: 'Kadar air', kind: 'Numeric', minValue: null, maxValue: 14, unit: '%', isRequired: true },
        { id: 'pa2', sortOrder: 1, name: 'Bau apek', kind: 'PassFail', minValue: null, maxValue: null, unit: null, isRequired: true }] },
  })],
  // Perintah Produksi, BOM, MRP
  [/\/production-orders$/, () => ({ ...page([ORDER]), counts: { Draft: 0, Released: 0, InProgress: 1, late: 0 } })],
  [/\/production-orders\/spk-1$/, () => ORDER_DETAIL],
  [/\/boms$/, () => page([{ id: 'bom-1', bomNumber: 'BOM-202611-0001', itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', version: '1',
    name: 'Standar', outputQty: 100, isActive: true, isDefault: true, notes: null, updatedAt: '2026-11-16T01:00:00.000Z', inputCount: 2, byProductCount: 1,
    orderCount: 1, unitCost: 7592 }])],
  [/\/mrp$/, () => MRP],
  // Mutu
  [/\/quality\/settings$/, () => ({ isEnabled: true, startDate: '2026-11-01', holdEnabled: true, activePlans: 1 })],
  [/\/quality\/pending$/, () => ({
    data: [{ id: 'mv-1', movementNumber: 'SM-0001', date: '2026-11-16T01:00:00.000Z', stage: 'Receipt', itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah',
      unit: 'kg', quantity: 100, warehouseId: WH.id, warehouseName: WH.name, referenceType: 'GoodsReceipt', referenceId: 'gr-1', referenceNumber: 'STT-0001',
      partyName: 'PT Pemasok', isCancelled: false, planId: 'plan-1' }],
    counts: { Receipt: 1, Production: 0 }, enabled: true,
  })],
  [/\/quality\/inspections$/, () => page([INSPECTION])],
  [/\/quality\/inspections\/qc-1$/, () => INSPECTION],
  [/\/quality\/holds$/, () => ({ holdEnabled: true, data: [{ itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', warehouseId: WH.id,
    warehouseName: WH.name, stock: 100, pendingQty: 0, rejectedQty: 30, heldQty: 30, freeQty: 70 }] })],
  [/\/quality\/reports\/summary$/, () => ({
    suppliers: [{ partyId: 's1', partyName: 'PT Pemasok', inspections: 1, passed: 0, failed: 0, conditional: 1, quantity: 100, rejected: 30, passRate: 0,
      acceptRate: 100 }],
    items: [{ itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', stage: 'Receipt', inspections: 1, passed: 0, failed: 0, conditional: 1,
      quantity: 100, rejected: 30, passRate: 0, acceptRate: 100 }],
  })],
  // Harga & Batas Kredit
  [/\/sales-pricing\/settings$/, () => ({ mode: 'Block', includeOpenOrders: true, customersWithLimit: 1, customersOnHold: 1, canManageCredit: true })],
  [/\/sales-pricing\/customers$/, () => page([CREDIT])],
  [/\/sales-pricing\/customers\/c1$/, () => CREDIT],
  [/\/sales-pricing\/price-lists$/, () => page([PRICE_LIST, { ...PRICE_LIST, id: 'pl-2', code: 'STD', name: 'Harga Standar', isDefault: true, customerCount: 0,
    status: 'Expired', validTo: '2026-06-30' }])],
  [/\/sales-pricing\/price-lists\/pl-1$/, () => ({ ...PRICE_LIST, items: [
    { id: 'pi1', inventoryItemId: ITEM.id, serviceItemId: null, code: ITEM.code, name: ITEM.name, unit: 'kg', minQty: 0, price: 12000, discountPct: 0 },
    { id: 'pi2', inventoryItemId: ITEM.id, serviceItemId: null, code: ITEM.code, name: ITEM.name, unit: 'kg', minQty: 100, price: 11500, discountPct: 2 },
  ] })],
  [/\/service-items$/, () => ({ data: [] })],
  // Grup diskon, rebate & komisi
  [/\/sales-pricing\/incentive-settings$/, () => INCENTIVE_SETTINGS],
  [/\/sales-pricing\/discount-rules$/, () => page([DISCOUNT_RULE])],
  [/\/sales-pricing\/customer-groups\/members$/, () => [{ partyId: 'c1', groupId: 'cg-1', groupCode: 'DIST', groupName: 'Distributor' }]],
  [/\/sales-pricing\/customer-groups\/cg-1$/, () => ({ ...CUST_GROUP, members: [{ partyId: 'c1', partyName: 'PT Pelanggan Uji', isActive: true }] })],
  [/\/sales-pricing\/customer-groups$/, () => page([CUST_GROUP])],
  [/\/sales-pricing\/item-groups\/members$/, () => [{ inventoryItemId: ITEM.id, serviceItemId: null, groupId: 'ig-1', groupCode: 'PUPUK', groupName: 'Pupuk' }]],
  [/\/sales-pricing\/item-groups\/ig-1$/, () => ({ ...ITEM_GROUP, members: [{ inventoryItemId: ITEM.id, serviceItemId: null, code: ITEM.code, name: ITEM.name,
    unit: 'kg' }] })],
  [/\/sales-pricing\/item-groups$/, () => page([ITEM_GROUP])],
  [/\/sales-pricing\/salespeople$/, () => page([SALESPERSON])],
  [/\/sales-incentives\/rebates\/rb-1\/statement$/, () => ({ asOf: '2026-11-20', periodFrom: '2026-01-01', periodTo: '2026-11-20', started: true,
    tiers: [{ threshold: 0, ratePct: 1 }, { threshold: 10000000, ratePct: 2 }],
    lines: [{ partyId: 'c1', partyName: 'PT Pelanggan Uji', basisValue: 7500000, basisQty: 0, reachedThreshold: 0, ratePct: 1, nextThreshold: 10000000,
      nextRate: 2, toNextTier: 2500000, earned: 75000, previouslySettled: 60000, due: 15000, overSettled: 0 }],
    totals: { basisValue: 7500000, earned: 75000, previouslySettled: 60000, due: 15000, overSettled: 0 }, agreement: REBATE })],
  [/\/sales-incentives\/rebates\/rb-1$/, () => ({ ...REBATE, tiers: [{ threshold: 0, ratePct: 1 }, { threshold: 10000000, ratePct: 2 }],
    settlements: [SETTLEMENT] })],
  [/\/sales-incentives\/rebates$/, () => page([REBATE])],
  [/\/sales-incentives\/rebate-settlements\/rs-1$/, () => ({ ...SETTLEMENT, lines: [{ partyId: 'c1', partyName: 'PT Pelanggan Uji', basisValue: 6000000,
    basisQty: 0, ratePct: 1, earned: 60000, previouslySettled: 0, amount: 60000, depositPaymentId: 'pay-1', depositNumber: 'PAY-202611-0009',
    depositStatus: 'Submitted', refunded: 0, applied: 20000 }] })],
  [/\/sales-incentives\/commission\/preview$/, () => ({ date: '2026-11-20', basis: 'Invoiced', salespersonId: null,
    lines: [COMMISSION_LINE, { ...COMMISSION_LINE, lineId: 'l2', invoiceId: 'si-2', invoiceNumber: 'SI-202611-0003', kind: 'Adjustment', baseAmount: 0,
      commission: 0, previous: 20000, amount: -20000 }],
    salespeople: [{ salespersonId: 'sp-1', salespersonCode: 'AND', salespersonName: 'Andi Sales', partyName: 'PT Agen', invoiceCount: 2, base: 1000000,
      newAmount: 50000, adjustment: -20000, amount: 30000 }],
    totals: { lineCount: 2, invoiceCount: 2, amount: 30000, skippedNoRule: 1 } })],
  [/\/sales-incentives\/commission-runs\/run-1$/, () => ({ ...COMMISSION_RUN, salespeople: [{ salespersonId: 'sp-1', salespersonCode: 'AND',
    salespersonName: 'Andi Sales', amount: 70000, lineCount: 2 }], lines: [COMMISSION_LINE] })],
  [/\/sales-incentives\/commission-runs$/, () => page([COMMISSION_RUN])],
  [/\/sales-incentives\/commission-rules$/, () => page([{ ...SCOPE_NONE, id: 'cr-1', salespersonId: 'sp-1', salespersonCode: 'AND',
    salespersonName: 'Andi Sales', itemGroupId: 'ig-1', itemGroupCode: 'PUPUK', itemGroupName: 'Pupuk', ratePct: 5, validFrom: null, validTo: null,
    isActive: true, notes: null, status: 'Active', updatedAt: '2026-11-20T01:00:00.000Z' }])],
  // Reservasi & Pick List
  [/\/stock-reservations\/settings$/, () => ({ isEnabled: true, activeReservations: 1, openPickLists: 1 })],
  [/\/stock-reservations\/availability$/, () => page([{ itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', warehouseId: WH.id,
    warehouseName: WH.name, stock: 40, qcHeld: 0, reserved: 50, available: -10 }])],
  [/\/stock-reservations$/, () => page([{ id: 'rs-1', itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', warehouseId: WH.id,
    warehouseName: WH.name, sourceType: 'SalesOrder', sourceId: 'so-1', sourceLineId: 'soi-1', sourceNumber: 'PSN-202611-0001', sourceParty: 'PT Pelanggan Uji',
    quantity: 50, openQty: 50, notes: null, isReleased: false, releaseReason: null, releasedAt: null, createdAt: '2026-11-17T01:00:00.000Z',
    createdByName: 'Admin', status: 'Open' }])],
  [/\/pick-lists$/, () => page([PICK])],
  // Hitung Siklus
  [/\/cycle-counts\/due$/, () => ({ dueCount: 1, total: 2, data: [
    { itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', abcClass: 'A', stock: 50, lastCounted: '2026-09-01', nextDue: '2026-10-01',
      daysOverdue: 47, isDue: true, openCount: null },
    { itemId: 'item-2', itemCode: 'KRG', itemName: 'Karung', unit: 'pcs', abcClass: 'C', stock: 80, lastCounted: '2026-11-01', nextDue: '2027-04-30',
      daysOverdue: null, isDue: false, openCount: 'CC-202611-0001' },
  ] })],
  [/\/cycle-counts\/settings$/, () => ({ classAPct: 80, classBPct: 95, basisDays: 365, freqADays: 30, freqBDays: 90, freqCDays: 180, tolerancePct: 2 })],
  [/\/cycle-counts\/accuracy$/, () => ({ days: 90, tolerancePct: 2, lines: 3, accurate: 2, accuracyPct: 66.7, absVarianceValue: 2000, netVarianceValue: -2000,
    byClass: [{ abcClass: 'A', lines: 2, accurate: 1, accuracyPct: 50 }, { abcClass: 'B', lines: 0, accurate: 0, accuracyPct: null },
      { abcClass: 'C', lines: 1, accurate: 1, accuracyPct: 100 }] })],
  [/\/cycle-counts\/classes$/, () => ({ ...page([{ itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, unit: 'kg', value: 5000000, sharePct: 80,
    cumulativePct: 80, autoClass: 'A', manualClass: null, abcClass: 'A', frequencyDays: 30 }]), counts: { A: 1, B: 0, C: 3 } })],
  [/\/cycle-counts$/, () => page([{ id: 'cc-1', countNumber: 'CC-202611-0001', date: '2026-11-18', warehouseId: WH.id, warehouseName: WH.name, status: 'Open',
    notes: null, countedBy: 'Budi', stockOpnameId: null, opnameNumber: null, createdByName: 'Admin', submittedAt: null, cancelReason: null, lineCount: 1, countedCount: 0 }])],
  [/\/cycle-counts\/cc-1$/, () => ({ id: 'cc-1', countNumber: 'CC-202611-0001', date: '2026-11-18', warehouseId: WH.id, warehouseName: WH.name, status: 'Open',
    notes: null, countedBy: 'Budi', stockOpnameId: null, opnameNumber: null, createdByName: 'Admin', submittedAt: null, cancelReason: null, lineCount: 1, countedCount: 0,
    lines: [{ id: 'ccl-1', lineNo: 1, itemId: 'item-2', itemCode: 'KRG', itemName: 'Karung', unit: 'pcs', abcClass: 'C', snapshotStock: 80, countedQty: null,
      systemStock: null, difference: null, unitCost: null, notes: null, varianceValue: null, isAccurate: null }] })],
  // Usulan Pembayaran
  [/\/payment-runs$/, () => page([{ id: 'run-1', runNumber: 'UPB-202611-0001', paymentDate: '2026-11-20', dueUntil: '2026-11-20', accountId: 'acc-cash',
    accountNumber: '1.1.2', accountName: 'Bank BCA', status: 'Draft', notes: null, createdByName: 'Admin', createdById: 'u1', approvedByName: null,
    approvedAt: null, paidAt: null, cancelReason: null, lineCount: 2, totalAmount: 3000000 }])],
  [/\/payment-runs\/run-1$/, () => ({ id: 'run-1', runNumber: 'UPB-202611-0001', paymentDate: '2026-11-20', dueUntil: '2026-11-20', accountId: 'acc-cash',
    accountNumber: '1.1.2', accountName: 'Bank BCA', status: 'Draft', notes: null, createdByName: 'Admin', createdById: 'u1', approvedByName: null,
    approvedAt: null, paidAt: null, cancelReason: null, lineCount: 2, totalAmount: 3000000,
    lines: [
      { id: 'rl-1', partyId: 's1', partyName: 'PT Pemasok A', amount: 1000000, bankName: 'BCA', bankCode: '014', bankAccountNumber: '1234567890',
        bankAccountName: 'PT Pemasok A', notes: null, paymentId: null, paymentNumber: null, paymentStatus: null, openOutstanding: 1500000 },
      { id: 'rl-2', partyId: 's2', partyName: 'PT Pemasok B', amount: 2000000, bankName: null, bankCode: null, bankAccountNumber: null,
        bankAccountName: null, notes: null, paymentId: null, paymentNumber: null, paymentStatus: null, openOutstanding: 2000000 },
    ] })],
  [/\/payment-runs\/candidates$/, () => []],
  // Pusat Biaya & Anggaran
  [/\/cost-accounting\/reports\/profit-loss$/, (url) => ({ startDate: url.searchParams.get('startDate'), endDate: url.searchParams.get('endDate'),
    costCenters: [{ id: 'cc-1', code: 'PRD', name: 'Produksi' }],
    rows: [
      { accountId: 'a-rev', accountNumber: '4.1', accountName: 'Penjualan', rootType: 'REVENUE', byCostCenter: { '': 2000000 }, total: 2000000 },
      { accountId: 'a-exp', accountNumber: '6.1', accountName: 'Beban Listrik', rootType: 'EXPENSE', byCostCenter: { 'cc-1': 1000000, '': 250000 }, total: 1250000 },
    ],
    netByCostCenter: { 'cc-1': -1000000, '': 1750000 }, totalRevenue: 2000000, totalExpense: 1250000, netIncome: 750000, untaggedAbs: 2250000 })],
  [/\/cost-accounting\/lines$/, () => ({ data: [{ id: 'jl-1', journalId: 'j-1', entryNumber: 'JV-202611-0001', date: '2026-11-17', narration: 'ATK kantor',
    description: null, accountId: 'a-exp', accountNumber: '6.1', accountName: 'Beban Listrik', rootType: 'EXPENSE', debit: 250000, credit: 0, amount: 250000,
    costCenterId: null, costCenterCode: null, costCenterName: null, source: null }], total: 1, page: 1, limit: 500, totalAmount: 250000 })],
  [/\/cost-accounting\/cost-centers$/, () => [{ id: 'cc-1', code: 'PRD', name: 'Produksi', branchId: 'br-1', branchName: 'Kantor Pusat', isActive: true, ruleCount: 1 }]],
  [/\/cost-accounting\/rules$/, () => [{ accountId: 'a-exp', accountNumber: '6.1', accountName: 'Beban Listrik', costCenterId: 'cc-1', costCenterCode: 'PRD',
    costCenterName: 'Produksi' }]],
  [/\/cost-accounting\/branches$/, () => [{ id: 'br-1', code: 'PUSAT', name: 'Kantor Pusat' }]],
  [/\/cost-accounting\/budgets$/, () => [{ id: 'b-1', fiscalYearId: 'fy-1', fiscalYearName: '2026', name: 'RKAP 2026', status: 'Draft', notes: null,
    approvedByName: null, approvedAt: null, expenseTotal: 900000, revenueTotal: 0, updatedAt: '2026-11-17T01:00:00.000Z' }]],
  [/\/cost-accounting\/budgets\/b-1\/vs-actual$/, () => ({ id: 'b-1', fiscalYearId: 'fy-1', fiscalYearName: '2026', name: 'RKAP 2026', status: 'Draft', notes: null,
    approvedByName: null, approvedAt: null, expenseTotal: 900000, revenueTotal: 0, updatedAt: '2026-11-17T01:00:00.000Z', periods: ['2026-10', '2026-11'],
    upTo: '2026-11', expenseBudgetToDate: 900000, expenseActualToDate: 1000000,
    rows: [{ accountId: 'a-exp', accountNumber: '6.1', accountName: 'Beban Listrik', rootType: 'EXPENSE', costCenterId: 'cc-1', costCenterCode: 'PRD',
      costCenterName: 'Produksi', amounts: { '2026-11': 900000 }, actuals: { '2026-10': 0, '2026-11': 1000000 }, budgetToDate: 900000, actualToDate: 1000000,
      variance: -100000, usedPct: 111.1, isOver: true }] })],
  // Pemasok Disetujui
  [/\/approved-suppliers\/settings$/, () => ({ mode: 'Block', controlledItems: 1, entries: 2 })],
  [/\/approved-suppliers$/, () => page([
    { id: 'as-1', itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, partyId: 's1', partyName: 'PT Pemasok Resmi', status: 'Approved',
      validFrom: null, validTo: '2026-06-30', supplierItemCode: 'CAT-77', leadTimeDays: 14, notes: null, approvedByName: 'Admin',
      updatedAt: '2026-11-17T01:00:00.000Z', effectiveStatus: 'Expired' },
    { id: 'as-2', itemId: ITEM.id, itemCode: ITEM.code, itemName: ITEM.name, partyId: 's2', partyName: 'PT Pemasok Hitam', status: 'Blocked',
      validFrom: null, validTo: null, supplierItemCode: null, leadTimeDays: null, notes: 'Mutu tidak konsisten', approvedByName: 'Admin',
      updatedAt: '2026-11-17T01:00:00.000Z', effectiveStatus: 'Blocked' },
  ])],
  [/\/pick-lists\/pl-9$/, () => ({ ...PICK, lines: [{ id: 'pll-1', lineNo: 1, salesOrderItemId: 'soi-1', itemId: ITEM.id, itemCode: ITEM.code,
    itemName: ITEM.name, unit: 'kg', quantity: 50, pickedQty: null, locationHint: 'A-01 · L-001 (50)', soRemaining: 50, reservedQty: 50 }] })],
  // Konsolidasi
  [/\/consolidation\/worksheet$/, () => KON_WS],
  [/\/consolidation\/rates$/, (url) => ({ period: url.searchParams.get('period'), periodEnd: '2026-10-31', fiscalYearStart: '2026-01-01', status: 'Open',
    currencies: [{ currencyCode: 'USD', defaultClosing: 15800, defaultClosingDate: '2026-10-30', defaultAverage: 15400, averageCount: 200, closingRate: 16000,
      averageRate: 15000, effectiveClosing: 16000, effectiveAverage: 15000, averageSource: 'override', entities: ['ANAK1'] }] })],
  [/\/consolidation\/imports\/sub-1\/\d{4}-\d{2}$/, () => ({ id: 'imp-1', fileName: 'tb-anak.csv', notes: null, lineCount: 2, totalDebit: 962.5,
    totalCredit: 962.5, importedAt: '2026-11-18T02:00:00.000Z', importedByName: 'Admin', entity: KON_SUB, period: '2026-10', status: 'Open', unmappedCount: 1,
    lines: [{ lineNo: 1, sourceCode: '1100', sourceName: 'Kas', counterpartyId: null, counterpartyCode: null, debit: 962.5, credit: 0, accountId: 'acc-cash',
      accountNumber: '1.1.1', accountName: 'Kas Kecil', rootType: 'ASSET' },
      { lineNo: 2, sourceCode: '2100', sourceName: 'Hutang ke induk', counterpartyId: 'parent', counterpartyCode: 'INDUK', debit: 0, credit: 962.5,
        accountId: null, accountNumber: null, accountName: null, rootType: null }] })],
  [/\/consolidation\/imports$/, (url) => ({ period: url.searchParams.get('period'), status: 'Open', entities: [KON_IMPORT,
    { ...KON_IMPORT, entityId: 'jv-1', code: 'KSO1', name: 'KSO Satu', currencyCode: 'IDR', importId: null, lineCount: null, totalDebit: null, totalCredit: null,
      fileName: null, importedAt: null, importedByName: null, unmappedCount: null, icLineCount: null }] })],
  [/\/consolidation\/entities\/sub-1\/maps$/, () => ({ entity: KON_SUB, mappedCount: 1, unmappedCount: 1, codes: [
    { sourceCode: '1100', sourceName: 'Kas', accountId: 'acc-cash', accountNumber: '1.1.1', accountName: 'Kas Kecil', rootType: 'ASSET', lastPeriod: '2026-10',
      occurrences: 1 },
    { sourceCode: '2100', sourceName: 'Hutang ke induk', accountId: null, accountNumber: null, accountName: null, rootType: null, lastPeriod: '2026-10',
      occurrences: 1 }] })],
  [/\/consolidation\/entities$/, () => [KON_PARENT, KON_SUB]],
  [/\/consolidation\/adjustments$/, (url) => ({ period: url.searchParams.get('period'), status: 'Open', data: [{ id: 'adj-1', number: 'KON-202610-0001',
    kind: 'Elimination', description: 'Laba belum terealisasi persediaan', entityId: 'sub-1', entityCode: 'ANAK1', createdByName: 'Admin',
    createdAt: '2026-11-18T03:00:00.000Z', total: 200000, lines: [
      { lineNo: 1, accountId: 'acc-rev', accountNumber: '4.1', accountName: 'Penjualan', specialLine: null, description: 'Margin induk', debit: 200000, credit: 0 },
      { lineNo: 2, accountId: null, accountNumber: null, accountName: 'Kepentingan nonpengendali', specialLine: 'NCI', description: null, debit: 0,
        credit: 200000 }] }] })],
  // NCR, FMEA & FAI
  [/\/quality-improvement\/ncr\/candidates$/, () => []],
  [/\/quality-improvement\/ncr\/ncr-1$/, () => ({ ...NCR, reviews: [{ id: 'rv1', reviewerId: 'u1', reviewerName: 'Admin', recommendation: 'ReturnToSupplier',
    comment: 'Di luar spek', createdAt: '2026-11-18T02:00:00.000Z' }], tally: { UseAsIs: 0, Rework: 0, ReturnToSupplier: 1, Scrap: 0 } })],
  [/\/quality-improvement\/ncr$/, () => ({ ...page([NCR]), stats: { open: 0, review: 1, dispositioned: 0, critical: 0, overdue: 1 } })],
  [/\/quality-improvement\/fmea\/fm-1$/, () => ({ ...FMEA, rows: [{ id: 'r1', lineNo: 1, step: 'Giling', failureMode: 'Beras patah', effect: 'Mutu turun',
    cause: 'Rol terlalu rapat', controls: 'Cek visual', severity: 8, occurrence: 5, detection: 4, rpn: 160, action: null, actionOwner: null, actionDue: null,
    actionTaken: null, newSeverity: null, newOccurrence: null, newDetection: null, newRpn: null, isHigh: true, needsAction: true }] })],
  [/\/quality-improvement\/fmea$/, () => ({ data: [FMEA], total: 1 })],
  [/\/quality-improvement\/fai\/fai-1$/, () => ({ ...FAI, characteristics: [
    { id: 'c1', lineNo: 1, characteristic: 'Kadar air', specification: null, minValue: null, maxValue: 14, unit: '%', measuredValue: 13.2, measuredText: null,
      result: 'Pass', notes: null },
    { id: 'c2', lineNo: 2, characteristic: 'Butir hampa', specification: null, minValue: 0, maxValue: 3, unit: '%', measuredValue: 4.1, measuredText: null,
      result: 'Fail', notes: null }] })],
  [/\/quality-improvement\/fai$/, () => ({ data: [FAI], total: 1 })],
  // Kanban
  [/\/kanban\/circuits\/kb-1$/, () => ({ ...KB_CIRCUIT, replenishments: [KB_REP],
    events: [{ id: 'e1', event: 'Emptied', cardNo: 2, at: '2026-11-18T01:00:00.000Z', cycleMinutes: null, replenishmentNumber: null, byName: 'Admin' }],
    suggestion: { basisDays: 90, usage: 900, dailyUsage: 10, suggestedCards: 3 } })],
  [/\/kanban\/circuits$/, () => ({ data: [KB_CIRCUIT], total: 1, summary: { circuits: 1, emptyCards: 1, inProcessCards: 1, critical: 0 } })],
  [/\/kanban\/replenishments$/, () => ({ data: [KB_REP], total: 1 })],
  [/\/kanban\/suggest$/, () => ({ basisDays: 90, usage: 900, dailyUsage: 10, suggestedCards: 3 })],
  // Pusat kerja & kapasitas
  [/\/routing\/work-centers$/, () => [{ id: 'wc-1', code: 'HUL', name: 'Huller 1', hoursPerDay: 8, units: 2, efficiencyPct: 75, workingDays: '1111110',
    hourlyCost: 150000, costCenterId: null, costCenterCode: null, costCenterName: null, isActive: true, notes: null, routingCount: 2, openHours: 26.5,
    dailyCapacity: 12 }]],
  [/\/routing\/capacity$/, (url) => ({ from: url.searchParams.get('from'), to: url.searchParams.get('to'), includeDraft: false,
    days: ['2026-11-18', '2026-11-19', '2026-11-22'],
    workCenters: [{ id: 'wc-1', code: 'HUL', name: 'Huller 1', dailyCapacity: 12, available: 24, load: 26.5, utilizationPct: 110.4, overloadDays: 1,
      loadAfterRange: 0, days: [{ date: '2026-11-18', available: 12, load: 18 }, { date: '2026-11-19', available: 12, load: 8.5 },
        { date: '2026-11-22', available: 0, load: 0 }] }],
    operations: [{ id: 'op-1', productionOrderId: 'spk-1', opNo: 10, name: 'Giling', workCenterId: 'wc-1', workCenterCode: 'HUL', workCenterName: 'Huller 1',
      plannedQty: 500, plannedHours: 10.5, actualHours: 4, status: 'InProgress', orderNumber: 'SPK-202611-0001', itemName: 'Beras Premium', unit: 'kg',
      remainingHours: 6.5, loadStart: '2026-11-18', loadEnd: '2026-11-19', lateVsOrder: true, plannedStart: '2026-11-17', plannedEnd: '2026-11-18',
      isLate: false, goodQty: '200', scrapQty: '3', hourlyCost: 150000, setupMinutes: 30, runMinutes: 1.2, startedAt: null, finishedAt: null,
      standardCost: 1575000, actualCost: 600000 }] })],
  [/\/routing\/queue$/, () => [{ id: 'op-1', productionOrderId: 'spk-1', opNo: 10, name: 'Giling', workCenterId: 'wc-1', workCenterCode: 'HUL',
    workCenterName: 'Huller 1', plannedQty: 500, plannedHours: 10.5, actualHours: 4, status: 'InProgress', orderNumber: 'SPK-202611-0001',
    itemName: 'Beras Premium', unit: 'kg', plannedStart: '2026-11-17', plannedEnd: '2026-11-18', isLate: true, goodQty: '200', scrapQty: '3',
    hourlyCost: 150000, setupMinutes: 30, runMinutes: 1.2, startedAt: null, finishedAt: null, standardCost: 1575000, actualCost: 600000 }]],
  [/\/routing\/downtime$/, () => [{ id: 'dt-1', workCenterId: null, workCenterCode: null, workCenterName: null, date: '2026-12-25', hours: 0, reason: 'Natal' }]],
  [/\/routing\/boms\/bom-1$/, () => ({ id: 'bom-1', bomNumber: 'BOM-202611-0001', version: '1', outputQty: 100, itemName: 'Beras Premium', unit: 'kg',
    batchHours: 2.5, batchCost: 375000, unitCost: 3750, draftOrders: 1,
    operations: [{ id: 'bo-1', opNo: 10, name: 'Giling', workCenterId: 'wc-1', workCenterCode: 'HUL', workCenterName: 'Huller 1', hourlyCost: 150000,
      setupMinutes: 30, runMinutes: 1.2, notes: null, batchHours: 2.5, batchCost: 375000 }] })],
  // Nomor seri
  [/\/serial-numbers\/pending$/, () => ({ data: [SN_MOVE], total: 1, counts: { in: 1, out: 2 } })],
  [/\/serial-numbers\/movements\/mv-sn-in$/, () => SN_MOVE],
  [/\/serial-numbers\/movements\/mv-sn-out$/, () => ({ ...SN_MOVE, id: 'mv-sn-out', movementType: 'Out', direction: 'Out', referenceType: 'DeliveryOrder',
    referenceNumber: 'SJ-0001', partyName: 'PT Pelanggan Uji', needed: 2, assigned: 0, remaining: 2, serials: [], sequence: null,
    available: [{ serialId: 'sn-3', serialNo: 'PMP-0003', receivedAt: '2026-11-02T01:00:00.000Z' },
      { serialId: 'sn-4', serialNo: 'PMP-0004', receivedAt: '2026-11-03T01:00:00.000Z' },
      { serialId: 'sn-5', serialNo: 'PMP-0005', receivedAt: '2026-11-04T01:00:00.000Z' }] })],
  [/\/serial-numbers\/items$/, () => [{ itemId: ITEM.id, itemCode: 'PMP', itemName: 'Pompa Air', unit: 'unit', trackSerial: true, trackedSince: '2026-11-01',
    warrantyMonths: 12, serialPrefix: 'PMP-', stock: 5, inStock: 4, serialCount: 6, pendingIn: 1, pendingOut: 2 }]],
  [/\/serial-numbers\/opening$/, () => ({ stockAtStart: 2, opened: 1, available: 1, trackedSince: '2026-11-01', itemName: 'Pompa Air', unit: 'unit',
    rows: [{ eventId: 'ev-o1', serialId: 'sn-1', serialNo: 'PMP-0001', inStock: false }] })],
  [/\/serial-numbers\/sn-1$/, () => ({ ...SN_ROW, events: [
    { id: 'e1', sourceType: 'Opening', direction: 'In', date: '2026-10-31T16:59:59.999Z', warehouseId: WH.id, warehouseName: WH.name, movementId: null,
      movementNumber: null, movementType: null, referenceType: null, referenceNumber: null, partyName: null, createdByName: 'Admin' },
    { id: 'e2', sourceType: 'Movement', direction: 'Out', date: '2026-11-18T03:00:00.000Z', warehouseId: WH.id, warehouseName: WH.name, movementId: 'mv-sn-out',
      movementNumber: 'SM-202611-0102', movementType: 'Out', referenceType: 'DeliveryOrder', referenceNumber: 'SJ-0001', partyName: 'PT Pelanggan Uji',
      createdByName: 'Admin' }] })],
  [/\/serial-numbers$/, () => page([SN_ROW])],
  // Valas & Kurs
  [/\/fx\/currencies$/, () => [
    { code: 'IDR', name: 'Rupiah', symbol: 'Rp', decimals: 2, isActive: true, latestRate: null, latestDate: null },
    { code: 'USD', name: 'Dolar Amerika', symbol: '$', decimals: 2, isActive: true, latestRate: 15600, latestDate: '2026-10-31' },
    { code: 'EUR', name: 'Euro', symbol: null, decimals: 2, isActive: true, latestRate: null, latestDate: null },
  ]],
  [/\/fx\/rates$/, () => page([{ id: 'r1', currencyCode: 'USD', rateDate: '2026-10-31', rate: 15600, source: 'BI', notes: 'JISDOR', createdByName: 'Admin' }])],
  [/\/fx\/rate$/, () => ({ found: true, currencyCode: 'USD', rate: 15300, rateDate: '2026-11-18', source: 'Manual' })],
  [/\/fx\/documents\/candidates$/, () => []],
  [/\/fx\/documents\/fxd-1$/, () => ({ ...FX_DOC, settlements: [{ id: 'st-1', date: '2026-11-10', foreignAmount: 500, rate: 15300,
    idrAtDocumentRate: 7500000, idrAtPaymentRate: 7650000, fxGain: -150000, paymentNumber: 'PAY-0001', journalNumber: 'JV-0001' }] })],
  [/\/fx\/documents$/, () => page([FX_DOC])],
  [/\/fx\/revaluations\/preview$/, (url) => ({ period: url.searchParams.get('period'), rateDate: '2026-10-31', alreadyPosted: false, missingRates: ['EUR'],
    closingRates: { USD: 15600, EUR: null }, totalGain: 0, totalLoss: 300000, net: -300000,
    lines: [{ fxDocumentId: 'fxd-1', docType: 'PurchaseInvoice', docNumber: 'PI-202611-0001', partyName: 'PT Pemasok Impor', currencyCode: 'USD',
      foreignOutstanding: 500, bookIdr: 7500000, closingRate: 15600, revaluedIdr: 7800000, gain: -300000 }] })],
  [/\/fx\/revaluations$/, () => [{ id: 'rv-1', period: '2026-09', rateDate: '2026-09-30', totalGain: 1200000, totalLoss: 0, journalNumber: 'JV-0009',
    reversalNumber: 'JV-0010', createdByName: 'Admin', lineCount: 2 }]],
  [/\/quality\/plans$/, () => page([{ id: 'plan-1', itemId: 'gabah', itemCode: 'GBH', itemName: 'Gabah', unit: 'kg', stage: 'Receipt', name: 'Penerimaan gabah',
    sampleNote: null, isActive: true, paramCount: 4, updatedAt: '2026-11-16T01:00:00.000Z' }])],
];

let inflight = 0;
let unmatched: string[] = [];
let errors: string[] = [];

beforeEach(() => {
  inflight = 0;
  unmatched = [];
  errors = [];
  localStorage.setItem('erp_user', JSON.stringify({ id: 'u1', username: 'admin', fullName: 'Admin', role: 'ADMIN', isSuperAdmin: true }));
  window.addEventListener('error', onWindowError);
  vi.spyOn(console, 'error').mockImplementation((...args: unknown[]) => {
    const text = args.map((a) => (a instanceof Error ? `${a.name}: ${a.message}` : String(a))).join(' ');
    if (!text.includes('not wrapped in act')) errors.push(text.slice(0, 400));
  });
  server.use(http.get('*/api/erp/*', async ({ request }) => {
    inflight += 1;
    try {
      const url = new URL(request.url);
      const path = url.pathname.replace(/^.*\/api\/erp/, '');
      const hit = FIXTURES.find(([re]) => re.test(path));
      if (!hit) unmatched.push(path);
      return HttpResponse.json(hit ? hit[1](url) : page([]));
    } finally {
      inflight -= 1;
    }
  }));
});

afterEach(() => {
  window.removeEventListener('error', onWindowError);
  vi.restoreAllMocks();
});

/** Error render yang tidak tertangkap (React melaporkannya lewat window, bukan console.error). */
function onWindowError(event: ErrorEvent) {
  errors.push(`uncaught: ${event.message}`);
}

function renderAt(route: string, element: ReactElement) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <I18nextProvider i18n={i18n}>
        <MemoryRouter initialEntries={[route]}>
          <Suspense fallback={<p>memuat…</p>}>{element}</Suspense>
        </MemoryRouter>
      </I18nextProvider>
    </QueryClientProvider>,
  );
}

/** Tunggu judul halaman, lalu sampai tidak ada permintaan berjalan dan tampilan berhenti berubah. */
async function settled(title: string) {
  expect((await screen.findAllByText(title, undefined, { timeout: 10_000 })).length).toBeGreaterThan(0);
  await waitFor(() => expect(inflight).toBe(0), { timeout: 10_000 });
  await new Promise((resolve) => setTimeout(resolve, 150));
  await waitFor(() => expect(inflight).toBe(0), { timeout: 10_000 });
}

const PAGES: Array<{ name: string; path: string; element: ReactElement; title: string; tabs: string[] }> = [
  { name: 'Pajak', path: '/tax', element: <Tax />, title: idTax.page.title, tabs: ['output', 'input', 'withholding', 'period', 'master'] },
  { name: 'Kawasan Berikat', path: '/bonded-zone', element: <BondedZone />, title: idBonded.page.title,
    tabs: ['documents', 'scrap', 'reports', 'check', 'master'] },
  { name: 'Permintaan Pembelian', path: '/purchase-requisitions', element: <PurchaseRequisitions />, title: idRequisition.page.title,
    tabs: ['requisitions', 'approvals', 'rfqs', 'matrix'] },
  { name: 'Pindai Gudang', path: '/warehouse-scan', element: <WarehouseScan />, title: idBarcode.page.title, tabs: ['check', 'putaway', 'move', 'pick', 'count'] },
  { name: 'Label & Barcode', path: '/barcode-labels', element: <BarcodeLabels />, title: idBarcode.labelPage.title, tabs: ['labels', 'codes'] },
  { name: 'Lot & Rak', path: '/lot-bin', element: <LotBin />, title: idLotbin.page.title, tabs: ['stock', 'pending', 'expiry', 'transfers', 'master'] },
  { name: 'Perintah Produksi & BOM', path: '/production-orders', element: <ProductionOrders />, title: idManufacturing.page.title, tabs: ['orders', 'mrp', 'boms'] },
  { name: 'Mutu (QC)', path: '/quality', element: <Quality />, title: idQuality.page.title, tabs: ['pending', 'inspections', 'holds', 'reports', 'master'] },
  { name: 'Harga, Diskon & Kredit', path: '/sales-pricing', element: <SalesPricing />, title: idPricing.page.title,
    tabs: ['credit', 'lists', 'discounts', 'settings'] },
  { name: 'Rebate & Komisi', path: '/sales-incentives', element: <SalesIncentives />, title: idIncentive.page.title, tabs: ['rebates', 'commission', 'setup'] },
  { name: 'Jadwal Kirim', path: '/delivery-schedule', element: <DeliverySchedule />, title: idSchedule.page.title, tabs: ['plan', 'performance'] },
  { name: 'Kontrak & Subkontrak', path: '/purchase-contracts', element: <PurchaseContracts />, title: idContract.page.title, tabs: ['list', 'settings'] },
  { name: 'Proyek', path: '/projects', element: <Projects />, title: idProject.page.title, tabs: ['list', 'settings'] },
  { name: 'Dokumen Terkendali', path: '/documents', element: <Documents />, title: idDocument.page.title, tabs: ['list'] },
  { name: 'Pemeliharaan (izin kerja & kondisi)', path: '/ga/maintenance', element: <GaMaintenancePage />, title: idEam.maintenance.page.title,
    tabs: ['permits', 'condition'] },
  { name: 'Hitung Siklus', path: '/cycle-counts', element: <CycleCounts />, title: idCycleCount.page.title, tabs: ['due', 'sheets', 'classes', 'settings'] },
  { name: 'Konsolidasi', path: '/consolidation', element: <Consolidation />, title: idKon.page.title,
    tabs: ['worksheet', 'balances', 'adjustments', 'entities'] },
  { name: 'NCR, FMEA & FAI', path: '/quality-improvement', element: <QualityImprovement />, title: idQi.page.title, tabs: ['ncr', 'fmea', 'fai'] },
  { name: 'Kanban', path: '/kanban', element: <Kanban />, title: idKanban.page.title, tabs: ['board', 'replenishments'] },
  { name: 'Pusat Kerja & Kapasitas', path: '/work-centers', element: <WorkCenters />, title: idRouting.page.title,
    tabs: ['capacity', 'queue', 'routing', 'centers', 'calendar'] },
  { name: 'Nomor Seri', path: '/serial-numbers', element: <SerialNumbers />, title: idSerial.page.title, tabs: ['pending', 'serials', 'items'] },
  { name: 'Valas & Kurs', path: '/currencies', element: <Currencies />, title: idFx.page.title, tabs: ['rates', 'documents', 'revaluation'] },
  { name: 'Usulan Pembayaran', path: '/payment-runs', element: <PaymentRuns />, title: idPaymentRun.page.title, tabs: ['list'] },
  { name: 'Pusat Biaya & Anggaran', path: '/cost-budget', element: <CostBudget />, title: idCosting.page.title, tabs: ['report', 'lines', 'budgets', 'setup'] },
  { name: 'Pemasok Disetujui', path: '/approved-suppliers', element: <ApprovedSuppliers />, title: idSupplier.page.title, tabs: ['list', 'settings'] },
  { name: 'Reservasi & Pick List', path: '/stock-reservations', element: <StockReservations />, title: idReservation.page.title,
    tabs: ['availability', 'reservations', 'pick-lists', 'settings'] },
];

// Render bertahap (halaman → namespace terjemahan → data) bisa melewati batas bawaan 5 detik saat mesin sibuk.
describe('halaman modul baru tampil tanpa error', { timeout: 20_000 }, () => {
  for (const p of PAGES) {
    for (const tab of p.tabs) {
      it(`${p.name} — tab ${tab}`, async () => {
        renderAt(`${p.path}?tab=${tab}`, p.element);
        await settled(p.title);
        expect(errors, `console.error:\n${errors.join('\n')}`).toEqual([]);
      });
    }
  }

  it('Pindai Gudang memulihkan draf Ambil hanya untuk akun pemilik dan menghapusnya setelah berhasil', async () => {
    const user = userEvent.setup();
    const route = '/warehouse-scan?tab=pick&pick=pl-9';
    const name = idBarcode.pick.pickedFor.replace('{{name}}', ITEM.name);
    const field = () => screen.findByRole('spinbutton', { name });
    const owner = localStorage.getItem('erp_user')!;
    let saved: unknown;
    server.use(http.put('*/api/erp/pick-lists/pl-9/picked', async ({ request }) => {
      saved = await request.json();
      return HttpResponse.json({ ...PICK, status: 'Picked' });
    }));
    let view = renderAt(route, <WarehouseScan />);
    await user.type(await field(), '50');
    view.unmount();
    localStorage.setItem('erp_user', JSON.stringify({ id: 'u2', isSuperAdmin: true }));
    view = renderAt(route, <WarehouseScan />);
    expect(await field()).toHaveValue(null);
    view.unmount();
    localStorage.setItem('erp_user', owner);
    view = renderAt(route, <WarehouseScan />);
    expect(await field()).toHaveValue(50);
    await user.click(screen.getByRole('button', { name: idBarcode.pick.finish }));
    await screen.findByText(idBarcode.pick.scanList);
    expect(saved).toEqual({ lines: [{ id: 'pll-1', pickedQty: 50 }] });
    view.unmount();
    renderAt(route, <WarehouseScan />);
    expect(await field()).toHaveValue(null);
    expect(errors).toEqual([]);
  });

  it('Pindai Gudang mempertahankan baris lain saat hasil hitung berubah di server', async () => {
    const user = userEvent.setup();
    const route = '/warehouse-scan?tab=count&count=cc-1';
    const requests: unknown[] = [];
    const sheet = () => ({
      id: 'cc-1', countNumber: 'CC-1', warehouseName: WH.name, date: '2026-11-18', status: 'Open',
      lines: [
        { id: 'a', itemId: 'a', itemName: 'Karung', itemCode: 'K', unit: 'pcs', countedQty: requests.length ? 0 : null, notes: null },
        { id: 'b', itemId: 'b', itemName: 'Gula', itemCode: 'G', unit: 'kg', countedQty: requests.length > 1 ? 7 : 3, notes: 'Gudang A' },
      ],
    });
    server.use(
      http.get('*/api/erp/cycle-counts/cc-1', () => HttpResponse.json(sheet())),
      http.put('*/api/erp/cycle-counts/cc-1/counts', async ({ request }) => {
        requests.push(await request.json());
        return requests.length === 1 ? HttpResponse.json({ error: 'Konflik' }, { status: 409 }) : HttpResponse.json(sheet());
      }),
    );
    const field = (name: string) => screen.findByRole('spinbutton', { name: idBarcode.count.countedFor.replace('{{name}}', name) });
    const save = (n: number) => screen.getByRole('button', { name: idBarcode.count.save.replace('{{count}}', String(n)) });
    const view = renderAt(route, <WarehouseScan />);
    await user.type(await field('Karung'), '4');
    await user.clear(await field('Gula'));
    await user.type(await field('Gula'), '7');
    await user.click(save(2));
    await screen.findByText(idBarcode.count.useServer);
    expect(save(2)).toBeDisabled();
    expect(requests[0]).toEqual({ lines: [
      { id: 'a', countedQty: 4, notes: null, previous: { countedQty: null, notes: null } },
      { id: 'b', countedQty: 7, notes: 'Gudang A', previous: { countedQty: 3, notes: 'Gudang A' } },
    ] });
    view.unmount();
    renderAt(route, <WarehouseScan />);
    expect(await field('Karung')).toHaveValue(4);
    await user.click(await screen.findByText(idBarcode.count.useServer));
    expect(await field('Karung')).toHaveValue(0);
    expect(await field('Gula')).toHaveValue(7);
    await user.click(save(1));
    await waitFor(() => expect(save(0)).toBeDisabled());
    expect(requests[1]).toEqual({ lines: [
      { id: 'b', countedQty: 7, notes: 'Gudang A', previous: { countedQty: 3, notes: 'Gudang A' } },
    ] });
    expect(errors).toEqual([]);
  });

  it('Hitung Siklus memperbarui nilai pembanding setelah simpan sementara', async () => {
    const user = userEvent.setup();
    const writes: unknown[] = [];
    const sheet = () => ({
      id: 'cc-1', countNumber: 'CC-1', warehouseName: WH.name, date: '2026-11-18', status: 'Open',
      lines: [{ id: 'a', itemId: 'a', itemName: 'Karung', itemCode: 'K', abcClass: 'C', unit: 'pcs',
        countedQty: writes.length ? 4 : null, notes: writes.length ? 'Rak A' : null }],
    });
    server.use(
      http.get('*/api/erp/cycle-counts/cc-1', () => HttpResponse.json(sheet())),
      http.put('*/api/erp/cycle-counts/cc-1/counts', async ({ request }) => {
        writes.push(await request.json());
        return HttpResponse.json(sheet());
      }),
    );
    renderAt('/cycle-counts?tab=sheets&sheet=cc-1', <CycleCounts />);
    await settled(idCycleCount.page.title);
    const dialog = within(await screen.findByRole('dialog'));
    const save = () => dialog.getByRole('button', { name: idCycleCount.sheet.save });
    await user.type(await dialog.findByLabelText('Hasil hitung Karung'), '4');
    await user.type(dialog.getByLabelText('Catatan Karung'), 'Rak A');
    await user.click(save());
    await waitFor(() => { expect(writes).toHaveLength(1); expect(save()).toBeEnabled(); });
    await user.click(save());
    await waitFor(() => { expect(writes).toHaveLength(2); expect(save()).toBeEnabled(); });
    expect(writes[0]).toMatchObject({ lines: [{ countedQty: 4, notes: 'Rak A', previous: { countedQty: null, notes: null } }] });
    expect(writes[1]).toMatchObject({ lines: [{ previous: { countedQty: 4, notes: 'Rak A' } }] });
    expect(errors).toEqual([]);
  });

  it('Pindai Gudang memakai stok rak yang sama saat beralih antara Cek dan Pindah Rak', async () => {
    const user = userEvent.setup();
    renderAt('/warehouse-scan', <WarehouseScan />);
    await settled(idBarcode.page.title);
    for (const tab of ['check', 'move', 'check'] as const) {
      await user.click(screen.getByRole('tab', { name: idBarcode.page.tabs[tab] }));
      await user.type(screen.getByPlaceholderText(idBarcode.scan.placeholder), 'A-01{Enter}');
      expect(await screen.findByText(ITEM.name)).toBeInTheDocument();
    }
    expect(unmatched).toEqual([]);
    expect(errors).toEqual([]);
  });

  it('Lot & Rak menampilkan saldo, stok belum dialokasikan, dan pelacakan lot', async () => {
    renderAt('/lot-bin?lot=lot-1', <LotBin />);
    await settled(idLotbin.page.title);
    expect((await screen.findAllByText('L-001')).length).toBeGreaterThan(0);
    expect(screen.getAllByText(idLotbin.stock.unallocated.title, { exact: false }).length).toBeGreaterThan(0);
    expect(await screen.findByText(idLotbin.trace.history)).toBeInTheDocument();
    expect(screen.getByText(idLotbin.trace.quality)).toBeInTheDocument();
    expect(errors, errors.join('\n')).toEqual([]);
  });

  it('Detail SPK menampilkan operasi routing dengan realisasi dan perkiraan selesai', async () => {
    renderAt('/production-orders?spk=spk-1', <ProductionOrders />);
    await settled(idManufacturing.page.title);
    expect(await screen.findByText(idRouting.ops.title)).toBeInTheDocument();
    expect(screen.getByText(/melewati rencana selesai SPK/)).toBeInTheDocument();
    expect(screen.getByText('4 / 10,5')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: idRouting.ops.reschedule })).toBeInTheDocument();
    expect(errors, errors.join('\n')).toEqual([]);
  });

  it('Detail SPK menampilkan kebutuhan bahan, kekurangan, dan dokumen terkait', async () => {
    renderAt('/production-orders?spk=spk-1', <ProductionOrders />);
    await settled(idManufacturing.page.title);
    expect(await screen.findByText(idManufacturing.order.materials)).toBeInTheDocument();
    expect(screen.getByText('Gabah')).toBeInTheDocument();
    expect(screen.getByText('DPR-0001')).toBeInTheDocument();
    expect(screen.getByText('SPP-202611-0001')).toBeInTheDocument();
    expect(errors, errors.join('\n')).toEqual([]);
  });

  it('MRP menampilkan saran beli, jadwal terlambat, dan pesan majukan', async () => {
    renderAt('/production-orders?tab=mrp', <ProductionOrders />);
    await settled(idManufacturing.page.title);
    expect(await screen.findByText('Gabah')).toBeInTheDocument();
    expect(screen.getByText(idManufacturing.mrp.actions.Buy)).toBeInTheDocument();
    expect(screen.getAllByText(idManufacturing.mrp.late).length).toBeGreaterThan(0);
    expect(screen.getByText(/Majukan dari/)).toBeInTheDocument();
    expect(errors, errors.join('\n')).toEqual([]);
  });

  it('Detail pemeriksaan QC menampilkan nilai parameter dan form tindak lanjut', async () => {
    renderAt('/quality?tab=inspections&insp=qc-1', <Quality />);
    await settled(idQuality.page.title);
    expect(await screen.findByText('Kadar air')).toBeInTheDocument();
    expect(screen.getByText(idQuality.detail.setDisposition)).toBeInTheDocument();
    expect(errors, errors.join('\n')).toEqual([]);
  });

  // Dialog bertahap (klik → muat → isi) bisa melewati batas bawaan 5 detik di mesin yang sedang sibuk.
  describe('form & dialog utama terbuka', { timeout: 20_000 }, () => {
    const noErrors = () => expect(errors, errors.join('\n')).toEqual([]);

    it('Sisa KPI: aturan PPh pemasok × barang dan scrap Kawasan Berikat (ringkasan, detail, pemusnahan di pemeriksaan)', async () => {
      const user = userEvent.setup();
      const tax = renderAt('/tax?tab=master', <Tax />);
      await settled(idTax.page.title);
      await user.click(screen.getByRole('button', { name: idTax.master.sections.pphRules }));
      expect(await screen.findByText('Sewa forklift')).toBeInTheDocument();
      expect(screen.getByText(idTax.master.pphRules.exempt)).toBeInTheDocument();
      expect(screen.getByText(idTax.master.pphRules.special)).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: idTax.master.pphRules.add }));
      const rule = await screen.findByRole('dialog');
      await user.click(within(rule).getByRole('button', { name: idTax.master.pphRules.modes.exempt }));
      expect(within(rule).getByText(idTax.master.pphRules.exemptHint)).toBeInTheDocument();
      noErrors();
      tax.unmount();

      const kb = renderAt('/bonded-zone?tab=scrap&open=scr-1', <BondedZone />);
      await settled(idBonded.page.title);
      const detail = await screen.findByRole('dialog');
      expect(await within(detail).findByText('SM-202611-0200', { exact: false })).toBeInTheDocument();
      expect(within(detail).getByRole('button', { name: idBonded.scrap.cancel })).toBeInTheDocument();
      await user.keyboard('{Escape}');
      expect(await screen.findByText(idBonded.scrap.summaryTitle)).toBeInTheDocument();
      expect(screen.getByText('KBS-202611-0002')).toBeInTheDocument();
      expect(screen.getByText(idBonded.scrap.noCustoms)).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: idBonded.scrap.createGenerate }));
      const create = await screen.findByRole('dialog');
      expect(within(create).getByText(idBonded.scrap.sourceHints.Damaged)).toBeInTheDocument();
      expect(within(create).getAllByText(idBonded.scrap.form.sourceItem).length).toBeGreaterThan(0);
      noErrors();
      kb.unmount();

      renderAt('/bonded-zone?tab=check', <BondedZone />);
      await settled(idBonded.page.title);
      expect(await screen.findByText('KBS-202611-0002')).toBeInTheDocument();
      expect(screen.getByText(idBonded.check.scraps, { exact: false })).toBeInTheDocument();
      noErrors();
    });

    it('Grup diskon, rebate & komisi: aturan diskon, grup pelanggan, rebate berjalan, penyelesaian, dan pratinjau komisi', async () => {
      const user = userEvent.setup();
      const pricing = renderAt('/sales-pricing?tab=discounts', <SalesPricing />);
      await settled(idPricing.page.title);
      expect(screen.getByText(idPricing.discounts.mode.Cascade.label)).toBeInTheDocument();
      expect(screen.getByText('Grup DIST · Distributor')).toBeInTheDocument();
      await user.click(await screen.findByRole('button', { name: 'Distributor pupuk' }));
      const rule = await screen.findByRole('dialog');
      expect(within(rule).getByText(idPricing.discounts.rules.priorityNote)).toBeInTheDocument();
      expect(within(rule).getByDisplayValue('DIST-PUPUK')).toBeInTheDocument();
      await user.keyboard('{Escape}');
      await user.click(screen.getByRole('button', { name: idPricing.discounts.sections.customerGroups }));
      await user.click(await screen.findByRole('button', { name: 'Distributor' }));
      const group = await screen.findByRole('dialog');
      expect(await within(group).findByText('PT Pelanggan Uji')).toBeInTheDocument();
      expect(within(group).getByRole('button', { name: 'Keluarkan PT Pelanggan Uji' })).toBeInTheDocument();
      noErrors();
      pricing.unmount();

      const rebates = renderAt('/sales-incentives', <SalesIncentives />);
      await settled(idIncentive.page.title);
      await user.click(await screen.findByRole('button', { name: 'Rebate distributor' }));
      const detail = await screen.findByRole('dialog');
      expect(await within(detail).findByText('PT Pelanggan Uji')).toBeInTheDocument();
      expect(within(detail).getByText(idIncentive.rebates.settleNote)).toBeInTheDocument();
      await waitFor(() => expect(within(detail).getByRole('button', { name: idIncentive.rebates.settle })).toBeEnabled());
      await user.click(within(detail).getByRole('button', { name: 'RBT-202611-0001' }));
      const settlement = (await screen.findAllByRole('dialog')).at(-1)!;
      expect(await within(settlement).findByText('PAY-202611-0009')).toBeInTheDocument();
      expect(within(settlement).getByRole('button', { name: idIncentive.rebates.cancel })).toBeInTheDocument();
      noErrors();
      rebates.unmount();

      renderAt('/sales-incentives?tab=commission', <SalesIncentives />);
      await settled(idIncentive.page.title);
      expect(await screen.findByText('SI-202611-0007')).toBeInTheDocument();
      expect(screen.getByText(idIncentive.commission.adjustmentNote)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'KMS-202611-0001' })).toBeInTheDocument();
      await waitFor(() => expect(screen.getByRole('button', { name: idIncentive.commission.post })).toBeEnabled());
      noErrors();
    });

    it('Jadwal Kirim: rencana terlambat & stok kurang, ketepatan kirim, bagian jadwal di SO, dan dialog atur jadwal', async () => {
      const user = userEvent.setup();
      const plan = renderAt('/delivery-schedule', <DeliverySchedule />);
      await settled(idSchedule.page.title);
      expect(await screen.findByText('Kurang 25 kg')).toBeInTheDocument();
      expect(screen.getByText('Terlambat 3 hari')).toBeInTheDocument();
      expect(screen.getByText(idSchedule.plan.noStockItem)).toBeInTheDocument();
      expect(screen.getByText('terkirim 10 dari 40')).toBeInTheDocument();
      const cards = within(screen.getByRole('group', { name: idSchedule.plan.summaryLabel })).getAllByRole('button');
      expect(cards).toHaveLength(6);
      await user.click(cards[0]);
      await waitFor(() => expect(cards[0]).toHaveAttribute('aria-pressed', 'true'));
      noErrors();
      plan.unmount();

      const perf = renderAt('/delivery-schedule?tab=performance', <DeliverySchedule />);
      await settled(idSchedule.page.title);
      expect((await screen.findAllByText('50%')).length).toBeGreaterThan(0);
      expect(screen.getByText('SJ-202611-0003')).toBeInTheDocument();
      expect(screen.getByText('Belum lengkap · terkirim 10 kg')).toBeInTheDocument();
      expect(screen.getByText('2,5 hari')).toBeInTheDocument();
      noErrors();
      perf.unmount();

      renderAt('/sales-orders', <OrderScheduleSection soId="so-1" canEdit />);
      expect(await screen.findByText('Terkirim, terlambat 2 hari')).toBeInTheDocument();
      expect(screen.getByText(idSchedule.status.partial)).toBeInTheDocument();
      expect(screen.getByText('Lengkap 12 Nov 2026 · SJ-202611-0003')).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: 'Riwayat perubahan jadwal (1)' }));
      expect(screen.getByText('Alasan: Permintaan pelanggan')).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: idSchedule.section.edit }));
      const dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText('Terjadwal 100 kg, sudah sama dengan pesanan.')).toBeInTheDocument();
      expect(within(dialog).getByText('Ikut tanggal kirim SO: 18 Nov 2026.')).toBeInTheDocument();
      await user.click(within(dialog).getAllByRole('button', { name: idSchedule.dialog.split.open })[0]);
      await user.click(within(dialog).getByRole('button', { name: idSchedule.dialog.split.apply }));
      expect(within(dialog).getAllByLabelText(/Tanggal kirim \d/)).toHaveLength(4);
      expect(within(dialog).getByText('Terjadwal 100 kg, sudah sama dengan pesanan.')).toBeInTheDocument();
      const save = within(dialog).getByRole('button', { name: idSchedule.dialog.save });
      expect(save).toBeDisabled();
      await user.type(within(dialog).getByLabelText(/Alasan perubahan/), 'Permintaan pelanggan');
      expect(save).toBeEnabled();
      noErrors();
    });

    it('Izin kerja & kondisi mesin: syarat terbit, isolasi, uji gas, form izin, grafik tren dengan keyboard, dan WO otomatis', async () => {
      const user = userEvent.setup();
      const permit = renderAt('/ga/maintenance?tab=permits&permit=ptw-1', <GaMaintenancePage />);
      await settled(idEam.maintenance.page.title);
      const detail = await screen.findByRole('dialog');
      expect(await within(detail).findByText('Las ulang flange pompa P-101')).toBeInTheDocument();
      expect(within(detail).getByText(idPermit.detail.blockersIssue)).toBeInTheDocument();
      expect(within(detail).getByText('Uji gas terakhir gagal; perbaiki kondisi lalu uji ulang.')).toBeInTheDocument();
      expect(within(detail).getByRole('button', { name: idPermit.isolation.verify })).toBeInTheDocument();
      expect(within(detail).getByRole('button', { name: idPermit.actions.issue })).toBeDisabled();
      expect(within(detail).getByText(idPermit.gas.failed)).toBeInTheDocument();
      expect(within(detail).getByRole('checkbox', { name: 'Alat pemadam api ringan (APAR) siap di lokasi' })).not.toBeChecked();
      noErrors();
      permit.unmount();

      const form = renderAt('/ga/maintenance?tab=permits&newPermit=new', <GaMaintenancePage />);
      await settled(idEam.maintenance.page.title);
      const dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText(idPermit.workType.CONFINED_SPACE)).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idPermit.form.createDraft })).toBeDisabled();
      await user.click(within(dialog).getByRole('button', { name: idPermit.form.addIsolation }));
      expect(within(dialog).getByLabelText(/Titik isolasi 1/)).toBeInTheDocument();
      noErrors();
      form.unmount();

      renderAt('/ga/maintenance?tab=condition&point=cp-1', <GaMaintenancePage />);
      await settled(idEam.maintenance.page.title);
      const point = await screen.findByRole('dialog');
      expect(await within(point).findByText('Bunyi kasar')).toBeInTheDocument();
      expect(within(point).getByText(idCondition.point.openWo)).toBeInTheDocument();
      const chart = within(point).getByRole('group', { name: 'Tren pembacaan Getaran bearing motor' });
      chart.focus();
      await user.keyboard('{ArrowLeft}');
      expect(await within(point).findByText(/5 mm\/s, Waspada/)).toBeInTheDocument();
      expect(within(point).getByRole('button', { name: idCondition.reading.save })).toBeDisabled();
      noErrors();
    });

    it('Kontrak pasokan: sisa komitmen, PO dari kontrak, dan call-off melebihi sisa ditandai', async () => {
      const user = userEvent.setup();
      renderAt('/purchase-contracts?contract=ktr-2', <PurchaseContracts />);
      await settled(idContract.page.title);
      const sd = await screen.findByRole('dialog');
      expect(await within(sd).findByText('Pasokan gabah musim 2027')).toBeInTheDocument();
      expect(within(sd).getByText('PO-202611-0007')).toBeInTheDocument();
      expect(within(sd).getByText(idContract.lines.open)).toBeInTheDocument();
      await user.click(within(sd).getByRole('button', { name: idContract.po.create }));
      const callOff = await screen.findByRole('dialog', { name: 'Buat PO dari kontrak KTR-202611-0002' }, { timeout: 10_000 });
      await user.type(within(callOff).getByLabelText('Kuantitas dipesan untuk Gabah kering giling'), '450');
      expect(await within(callOff).findByText(idContract.callOff.overRemaining)).toBeInTheDocument();
      expect(within(callOff).getByRole('button', { name: idContract.callOff.submit })).toBeEnabled();
      noErrors();
    });

    it('Subkontrak: sertifikat Draft dengan pratinjau & validasi kuantitas, retensi, dan riwayat adendum', async () => {
      const user = userEvent.setup();
      renderAt('/purchase-contracts?contract=ktr-1', <PurchaseContracts />);
      await settled(idContract.page.title);
      const wd = await screen.findByRole('dialog');
      expect(await within(wd).findByText('Pondasi gudang B')).toBeInTheDocument();
      expect(within(wd).getByText('PI-202611-0009')).toBeInTheDocument();
      expect(within(wd).getByText('Adendum #1')).toBeInTheDocument();
      expect(within(wd).getByRole('button', { name: idContract.retention.release })).toBeInTheDocument();
      expect(within(wd).getByRole('button', { name: idContract.cert.create })).toBeDisabled();
      await user.click(within(wd).getByRole('button', { name: 'BAP-202611-0002' }));
      const cert = await screen.findByRole('dialog', { name: 'Sertifikat BAP-202611-0002' }, { timeout: 10_000 });
      const galian = await within(cert).findByLabelText('Kuantitas s.d. sekarang untuk Galian tanah', undefined, { timeout: 10_000 });
      expect(galian).toHaveValue(200);
      await user.clear(galian);
      await user.type(galian, '90');
      expect(await within(cert).findByText('Tidak boleh di bawah yang sudah disahkan (100 m3).')).toBeInTheDocument();
      expect(within(cert).getByRole('button', { name: idContract.cert.certify })).toBeDisabled();
      noErrors();
    });

    it('Form subkontrak baru: baris BOQ wajib kuantitas dan tombol simpan menunggu isian', async () => {
      const user = userEvent.setup();
      renderAt('/purchase-contracts?new=Work', <PurchaseContracts />);
      await settled(idContract.page.title);
      const form = await screen.findByRole('dialog', { name: idContract.form.createTitle.Work }, { timeout: 10_000 });
      expect(within(form).getByText(idContract.form.boqLines)).toBeInTheDocument();
      expect(within(form).getByRole('button', { name: idContract.form.createDraft })).toBeDisabled();
      await user.click(within(form).getByRole('button', { name: idContract.form.addLine }));
      expect(within(form).getByLabelText(/Kuantitas BOQ baris 2/)).toBeInTheDocument();
      noErrors();
    });

    it('Proyek: ringkasan anggaran vs realisasi, progres aktif, baris jurnal & penandaan, serta termin siap ditagih', async () => {
      const user = userEvent.setup();
      const detail = (tab: string) => renderAt(`/projects/prj-1${tab ? `?tab=${tab}` : ''}`,
        <Routes><Route path="/projects/:id" element={<ProjectDetail />} /></Routes>);
      const overview = detail('');
      expect((await screen.findAllByText(/Gudang beku Cikarang/, undefined, { timeout: 10_000 })).length).toBeGreaterThan(0);
      await waitFor(() => expect(inflight).toBe(0));
      expect(screen.getByText(idProject.overview.eac)).toBeInTheDocument();
      expect(screen.getByRole('figure', { name: idProject.overview.byActivity })).toBeInTheDocument();
      expect(screen.getByText('Lewat anggaran Rp 1.000.000')).toBeInTheDocument();
      expect(screen.getByText('KTR-202611-0001')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: idProject.actions.complete })).toBeInTheDocument();
      noErrors();
      overview.unmount();

      const plan = detail('plan');
      expect(await screen.findByLabelText('Progres aktivitas 1 (%)', undefined, { timeout: 10_000 })).toHaveValue(50);
      await user.clear(screen.getByLabelText('Progres aktivitas 2 (%)'));
      await user.type(screen.getByLabelText('Progres aktivitas 2 (%)'), '25');
      expect(screen.getByRole('button', { name: 'Simpan progres (1)' })).toBeEnabled();
      await user.click(screen.getByRole('button', { name: idProject.plan.edit }));
      const editor = await screen.findByRole('dialog', { name: 'Rencana & anggaran PRJ-202611-0001' }, { timeout: 10_000 });
      expect(within(editor).getByRole('button', { name: 'Hapus aktivitas 2' })).toBeDisabled();
      noErrors();
      plan.unmount();

      const costs = detail('costs');
      expect(await screen.findByText('JV-PI-202611-0007', undefined, { timeout: 10_000 })).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: idProject.costs.assign }));
      const assign = await screen.findByRole('dialog', { name: 'Tandai baris jurnal ke PRJ-202611-0001' }, { timeout: 10_000 });
      await user.click(await within(assign).findByRole('checkbox', { name: /JV-PAY-202611-0002/ }, { timeout: 10_000 }));
      expect(within(assign).getByRole('button', { name: 'Tandai 1 baris' })).toBeEnabled();
      noErrors();
      costs.unmount();

      detail('billing');
      expect(await screen.findByText('Termin struktur 50%', undefined, { timeout: 10_000 })).toBeInTheDocument();
      expect(screen.getByText('SI-202610-0003')).toBeInTheDocument();
      expect(screen.getByText(idProject.billing.overdue)).toBeInTheDocument();
      expect(screen.getAllByRole('button', { name: idProject.billing.invoice })).toHaveLength(1);
      noErrors();
    });

    it('Dokumen terkendali: revisi diperiksa menunggu saya, riwayat & berkas, objek terkait, dan catatan tolak bisa diketik', async () => {
      const user = userEvent.setup();
      renderAt('/documents?document=doc-1', <Documents />);
      await settled(idDocument.page.title);
      const dlg = await screen.findByRole('dialog', undefined, { timeout: 10_000 });
      expect(await within(dlg).findByText('Revisi B sedang dikerjakan', undefined, { timeout: 10_000 })).toBeInTheDocument();
      expect(within(dlg).getByText('SOP-GDG-001-B.pdf')).toBeInTheDocument();
      expect(within(dlg).getByText('SOP-GDG-001-A.pdf')).toBeInTheDocument();
      expect(within(dlg).getByText(/Putaran 1: QA menolak/)).toBeInTheDocument();
      expect(within(dlg).getByText(/BRS · Beras Premium/)).toBeInTheDocument();
      expect(within(dlg).getByRole('button', { name: idDocument.actions.approve })).toBeInTheDocument();
      expect(within(dlg).queryByRole('button', { name: idDocument.actions.newRevision })).not.toBeInTheDocument();
      // Regresi focus trap dialog bertumpuk: konfirmasi tolak di atas dialog detail (yang memuat OptionPicker) harus
      // menerima fokus dan ketikan; sebelumnya trap dialog induk merebut fokus kembali ke tombol Tolak.
      await user.click(within(dlg).getByRole('button', { name: idDocument.actions.reject }));
      const confirm = await screen.findByRole('alertdialog', undefined, { timeout: 10_000 });
      const note = within(confirm).getByRole('textbox', { name: new RegExp(idDocument.confirm.rejectNote) });
      await waitFor(() => expect(note).toHaveFocus());
      await user.type(note, 'Batas kadar air');
      expect(note).toHaveValue('Batas kadar air');
      expect(note).toHaveFocus();
      noErrors();
    });

    it('Konsolidasi: atribusi KNP, masalah, lembar kerja per entitas, eliminasi, kurs, impor neraca saldo, dan pemetaan akun', async () => {
      const user = userEvent.setup();
      const ws = renderAt('/consolidation?period=2026-10', <Consolidation />);
      await settled(idKon.page.title);
      expect(screen.getByText(idKon.ws.pl.attribution)).toBeInTheDocument();
      expect(screen.getByText(/2 kode akun ANAK1 belum dipetakan/)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: idKon.ws.finalize })).toBeDisabled();
      expect(screen.getByText(/Tidak seimbang: selisih/)).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: idKon.ws.views.worksheet }));
      const table = await screen.findByRole('region', { name: /Lembar kerja konsolidasi 2026-10/ });
      expect(within(table).getByText('ANAK1')).toBeInTheDocument();
      expect(within(table).getByText(idKon.special.GOODWILL)).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: idKon.ws.views.eliminations }));
      expect(await screen.findByText('Eliminasi investasi pada ANAK1')).toBeInTheDocument();
      expect(screen.getByText(/ANAK1: saldo/)).toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: idKon.ws.rates }));
      const rates = await screen.findByRole('dialog');
      expect(await within(rates).findByText(/Dipakai: penutup 16\.000/)).toBeInTheDocument();
      noErrors();
      ws.unmount();

      const bal = renderAt('/consolidation?tab=balances&period=2026-10', <Consolidation />);
      await settled(idKon.page.title);
      await user.click(await screen.findByText('KSO1'));
      const imp = await screen.findByRole('dialog');
      await user.click(within(imp).getByRole('textbox', { name: idKon.import.paste }));
      await user.paste('Kode\tNama\tDebit\tKredit\tLawan\n1100\tKas\t1.500\t\t\n2100\tHutang\t\t1.500\tINDUK');
      expect(await within(imp).findByText(/Seimbang/)).toBeInTheDocument();
      expect(within(imp).getByRole('button', { name: idKon.import.save })).toBeEnabled();
      await user.paste('\n3100\tModal\t\t10\tZZZ');
      expect(await within(imp).findByText(/Kode lawan ZZZ tidak dikenal/)).toBeInTheDocument();
      expect(within(imp).getByRole('button', { name: idKon.import.save })).toBeDisabled();
      noErrors();
      bal.unmount();

      renderAt('/consolidation?tab=balances&period=2026-10', <Consolidation />);
      await settled(idKon.page.title);
      await user.click(await screen.findByText('ANAK1'));
      const detail = await screen.findByRole('dialog');
      expect(await within(detail).findByText(idKon.detail.unmapped)).toBeInTheDocument();
      await user.click(within(detail).getByRole('button', { name: idKon.balances.map }));
      const maps = await screen.findByRole('dialog');
      expect(await within(maps).findByText('1 dipetakan · 1 belum')).toBeInTheDocument();
      expect(within(maps).getByRole('button', { name: idKon.maps.auto })).toBeInTheDocument();
      noErrors();
    });

    it('Lot & Rak: dialog alokasi penyimpanan, saldo awal, dan pindah rak', async () => {
      const user = userEvent.setup();
      const view = renderAt('/lot-bin?tab=pending', <LotBin />);
      await settled(idLotbin.page.title);
      await user.click(await screen.findByRole('button', { name: 'SM-0001' }));
      const alloc = await screen.findByRole('dialog');
      expect(await within(alloc).findByText(idLotbin.lines.lotNumber)).toBeInTheDocument();
      expect(within(alloc).getByRole('button', { name: idLotbin.alloc.save })).toBeDisabled();
      noErrors();
      view.unmount();

      renderAt('/lot-bin', <LotBin />);
      await settled(idLotbin.page.title);
      await user.click((await screen.findAllByRole('button', { name: idLotbin.stock.opening }))[0]!);
      expect(await screen.findByText(idLotbin.opening.title)).toBeInTheDocument();
      // Dialog punya dua tombol "Tutup" (ikon X dan tombol footer); pakai yang di footer.
      await user.click(screen.getAllByRole('button', { name: idLotbin.common.close }).at(-1)!);
      await waitFor(() => expect(screen.queryByText(idLotbin.opening.title)).not.toBeInTheDocument());
      await user.click((await screen.findAllByRole('button', { name: idLotbin.stock.move }))[0]!);
      expect(await screen.findByText(idLotbin.transfers.dialogDescription)).toBeInTheDocument();
      noErrors();
    });

    it('Perintah Produksi: form SPK baru, form BOM baru, dan tindak lanjut MRP', async () => {
      const user = userEvent.setup();
      let view = renderAt('/production-orders', <ProductionOrders />);
      await settled(idManufacturing.page.title);
      await user.click((await screen.findAllByRole('button', { name: idManufacturing.order.create }))[0]!);
      expect(await screen.findByText(idManufacturing.order.dialogDescription)).toBeInTheDocument();
      noErrors();
      view.unmount();

      view = renderAt('/production-orders?tab=boms', <ProductionOrders />);
      await settled(idManufacturing.page.title);
      await user.click((await screen.findAllByRole('button', { name: idManufacturing.bom.create }))[0]!);
      expect(await screen.findByText(idManufacturing.bom.dialogDescription)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: idManufacturing.bom.addByProduct })).toBeInTheDocument();
      noErrors();
      view.unmount();

      renderAt('/production-orders?tab=mrp', <ProductionOrders />);
      await settled(idManufacturing.page.title);
      await user.click(await screen.findByRole('checkbox', { name: 'Gabah' }));
      await user.click(screen.getByRole('button', { name: /Buat SPP \(1\)/ }));
      expect(await screen.findByText(idManufacturing.mrp.requisitionTitle)).toBeInTheDocument();
      noErrors();
    });

    it('Mutu: form pemeriksaan mengevaluasi nilai terhadap spesifikasi, dan form rencana terbuka', async () => {
      const user = userEvent.setup();
      const view = renderAt('/quality', <Quality />);
      await settled(idQuality.page.title);
      await user.click(await screen.findByRole('button', { name: 'STT-0001' }));
      const dialog = await screen.findByRole('dialog');
      const moisture = await within(dialog).findByRole('spinbutton', { name: 'Kadar air' });
      expect(within(dialog).getByText(idQuality.inspect.incomplete)).toBeInTheDocument();
      await user.type(moisture, '15.2');
      await user.click(within(dialog).getByRole('radio', { name: idQuality.inspect.pass }));
      // Kadar air 15,2 > 14 → evaluasi otomatis & hasil akhir Gagal.
      await waitFor(() => expect(within(dialog).getAllByText(idQuality.results.Failed).length).toBeGreaterThanOrEqual(2));
      expect(within(dialog).getByLabelText(idQuality.inspect.outOfSpec)).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idQuality.inspect.save })).toBeEnabled();
      noErrors();
      view.unmount();

      renderAt('/quality?tab=master', <Quality />);
      await settled(idQuality.page.title);
      await user.click((await screen.findAllByRole('button', { name: idQuality.master.plans.create }))[0]!);
      expect(await screen.findByText(idQuality.master.plans.dialogDescription)).toBeInTheDocument();
      noErrors();
    });

    it('Hitung Siklus: jatuh tempo terlambat dan lembar hitung buta tanpa stok sistem', async () => {
      renderAt('/cycle-counts', <CycleCounts />);
      await settled(idCycleCount.page.title);
      expect(await screen.findByText('terlambat 47 hari')).toBeInTheDocument();
      expect(screen.getByRole('checkbox', { name: 'Pilih Karung' })).toHaveAttribute('aria-disabled', 'true');
      noErrors();
      const view = renderAt('/cycle-counts?tab=sheets&sheet=cc-1', <CycleCounts />);
      await settled(idCycleCount.page.title);
      const dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText(idCycleCount.sheet.blindNote)).toBeInTheDocument();
      expect(within(dialog).queryByText(idCycleCount.sheet.cols.system)).not.toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idCycleCount.sheet.submit })).toBeDisabled();
      noErrors();
      view.unmount();
    });

    it('NCR, FMEA & FAI: tindakan lewat batas, rekomendasi MRB, RPN tinggi, dan karakteristik FAI gagal', async () => {
      const list = renderAt('/quality-improvement', <QualityImprovement />);
      await settled(idQi.page.title);
      expect(await screen.findByText(/1 tindakan lewat batas/)).toBeInTheDocument();
      noErrors();
      list.unmount();

      const ncr = renderAt('/quality-improvement?open=ncr-1', <QualityImprovement />);
      await settled(idQi.page.title);
      let dialog = await screen.findByRole('dialog');
      expect(await within(dialog).findByText('Di luar spek', { exact: false })).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idQi.ncr.decide })).toBeDisabled();
      expect(within(dialog).getByText(idQi.ncr.overdue)).toBeInTheDocument();
      noErrors();
      ncr.unmount();

      const fmea = renderAt('/quality-improvement?tab=fmea&open=fm-1', <QualityImprovement />);
      await settled(idQi.page.title);
      dialog = await screen.findByRole('dialog');
      expect(await within(dialog).findByText('RPN 160')).toBeInTheDocument();
      expect(within(dialog).getByText(idQi.fmea.needsAction)).toBeInTheDocument();
      noErrors();
      fmea.unmount();

      renderAt('/quality-improvement?tab=fai&open=fai-1', <QualityImprovement />);
      await settled(idQi.page.title);
      dialog = await screen.findByRole('dialog');
      expect(await within(dialog).findByText('1 lolos · 1 gagal · 0 belum dinilai.')).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idQi.fai.approve })).toBeInTheDocument();
      noErrors();
    });

    it('Kanban: papan menandai kartu kosong, detail sirkuit, dan pengisian berjalan', async () => {
      const board = renderAt('/kanban', <Kanban />);
      await settled(idKanban.page.title);
      expect(await screen.findByText('1 sirkuit · 1 kartu kosong · 1 dalam pengisian.')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Buat pengisian (1 kartu)' })).toBeInTheDocument();
      expect(screen.getByText('Pembelian · PT Pemasok Ban', { exact: false })).toBeInTheDocument();
      expect(screen.getByRole('textbox', { name: idKanban.scan.title })).toBeInTheDocument();
      noErrors();
      board.unmount();

      const detail = renderAt('/kanban?circuit=kb-1', <Kanban />);
      await settled(idKanban.page.title);
      const dialog = await screen.findByRole('dialog');
      expect(await within(dialog).findByText('KB-202611-0001-02')).toBeInTheDocument();
      expect(within(dialog).getByText(/SPP-202611-0009/, { selector: 'p' })).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idKanban.actions.receive })).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idKanban.actions.print })).toBeInTheDocument();
      expect(within(dialog).getByText('2,5 hari')).toBeInTheDocument();
      noErrors();
      detail.unmount();

      renderAt('/kanban?tab=replenishments', <Kanban />);
      await settled(idKanban.page.title);
      expect(await screen.findByText('Disetujui', { exact: false })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'SPP-202611-0009' })).toHaveAttribute('href', '/purchase-requisitions?pr=pr1');
      noErrors();
    });

    it('Pusat Kerja & Kapasitas: beban berlebih ditandai, routing BOM, dan lapor pengerjaan dari antrian', async () => {
      const cap = renderAt('/work-centers', <WorkCenters />);
      await settled(idRouting.page.title);
      expect(await screen.findByText('1 hari lebih')).toBeInTheDocument();
      expect(screen.getByText('110,4%')).toBeInTheDocument();
      expect(screen.getByText(idRouting.capacity.closed)).toBeInTheDocument();
      expect(screen.getByText(idRouting.queue.lateOrder)).toBeInTheDocument();
      noErrors();
      cap.unmount();

      const rt = renderAt('/work-centers?tab=routing&bom=bom-1', <WorkCenters />);
      await settled(idRouting.page.title);
      expect(await screen.findByRole('textbox', { name: 'Nama operasi 10' })).toHaveValue('Giling');
      expect(screen.getByText(/Per batch 100 kg: 2,5 jam/)).toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: idRouting.routing.addOp }));
      expect(screen.getByRole('textbox', { name: 'Nama operasi 20' })).toHaveValue('');
      expect(screen.getByRole('button', { name: idRouting.routing.save })).toBeDisabled();
      noErrors();
      rt.unmount();

      renderAt('/work-centers?tab=queue', <WorkCenters />);
      await settled(idRouting.page.title);
      await userEvent.click(await screen.findByRole('button', { name: idRouting.ops.report }));
      const dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText('Lapor pengerjaan · 10 · Giling')).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idRouting.report.save })).toBeDisabled();
      noErrors();
    });

    it('Nomor Seri: isi urutan untuk barang masuk, pilih dari stok untuk barang keluar, dan riwayat garansi', async () => {
      const inView = renderAt('/serial-numbers?movement=mv-sn-in', <SerialNumbers />);
      await settled(idSerial.page.title);
      let dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText('Butuh 3 nomor seri · terpasang 1 · kurang 2.')).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: 'Lepas PMP-0002' })).toBeInTheDocument();
      await userEvent.click(within(dialog).getByRole('button', { name: /Isi urutan mulai PMP-0003/ }));
      expect(within(dialog).getByRole('textbox', { name: /Nomor seri \(satu per baris\)/ })).toHaveValue('PMP-0003\nPMP-0004');
      expect(within(dialog).getByRole('button', { name: 'Simpan 2 nomor' })).toBeEnabled();
      noErrors();
      inView.unmount();

      const outView = renderAt('/serial-numbers?movement=mv-sn-out', <SerialNumbers />);
      await settled(idSerial.page.title);
      dialog = await screen.findByRole('dialog');
      await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Pilih PMP-0003' }));
      await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Pilih PMP-0004' }));
      expect(within(dialog).getByRole('checkbox', { name: 'Pilih PMP-0005' })).toHaveAttribute('aria-disabled', 'true');
      expect(within(dialog).getByRole('button', { name: 'Pasang 2 nomor' })).toBeEnabled();
      expect(within(dialog).getByRole('button', { name: 'Pilih otomatis (2)' })).toBeInTheDocument();
      noErrors();
      outView.unmount();

      const items = renderAt('/serial-numbers?tab=items', <SerialNumbers />);
      await settled(idSerial.page.title);
      expect(await screen.findByText('selisih 1')).toBeInTheDocument();
      expect(screen.getByText('1 masuk · 2 keluar')).toBeInTheDocument();
      noErrors();
      items.unmount();

      renderAt('/serial-numbers?tab=serials&serial=sn-1', <SerialNumbers />);
      await settled(idSerial.page.title);
      dialog = await screen.findByRole('dialog');
      expect(await within(dialog).findByText(idSerial.detail.opening)).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: 'SM-202611-0102' })).toBeInTheDocument();
      expect(within(dialog).getAllByText('s.d. 18 Nov 2027').length).toBeGreaterThan(0);
      noErrors();
    });

    it('Valas & Kurs: mata uang tanpa kurs, revaluasi tertahan kurs kosong, dan pelunasan menampilkan rugi kurs', async () => {
      const rates = renderAt('/currencies', <Currencies />);
      await settled(idFx.page.title);
      expect(screen.getByText(idFx.currencies.noRate)).toBeInTheDocument();
      noErrors();
      rates.unmount();
      const reval = renderAt('/currencies?tab=revaluation', <Currencies />);
      await settled(idFx.page.title);
      expect(await screen.findByRole('alert', undefined, { timeout: 10_000 })).toHaveTextContent('EUR');
      expect(screen.getByRole('button', { name: idFx.reval.post })).toBeDisabled();
      expect(screen.getByText('JV-0009')).toBeInTheDocument();
      noErrors();
      reval.unmount();
      renderAt('/currencies?tab=documents', <Currencies />);
      await settled(idFx.page.title);
      await userEvent.click(await screen.findByRole('button', { name: 'PI-202611-0001' }, { timeout: 10_000 }));
      const dialog = await screen.findByRole('dialog', undefined, { timeout: 10_000 });
      expect(await within(dialog).findByText(/Rugi kurs/, undefined, { timeout: 10_000 })).toBeInTheDocument();
      expect(within(dialog).getByText('PAY-0001 · JV-0001')).toBeInTheDocument();
      expect(within(dialog).queryByRole('button', { name: idFx.detail.unregister })).not.toBeInTheDocument();
      noErrors();
    });

    it('Usulan Pembayaran: detail menandai pemasok tanpa rekening dan menawarkan ambil ulang rekening', async () => {
      renderAt('/payment-runs?run=run-1', <PaymentRuns />);
      await settled(idPaymentRun.page.title);
      const dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText(idPaymentRun.detail.missingBank)).toBeInTheDocument();
      expect(within(dialog).getByText(idPaymentRun.create.noBank)).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idPaymentRun.detail.refreshBanks })).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: idPaymentRun.detail.approve })).toBeInTheDocument();
      noErrors();
    });

    it('Pusat Biaya & Anggaran: kolom belum dialokasi, baris belum dialokasi, dan anggaran yang melampaui', async () => {
      renderAt('/cost-budget', <CostBudget />);
      await settled(idCosting.page.title);
      expect(screen.getAllByText(idCosting.pl.untagged).length).toBeGreaterThan(0);
      expect(screen.getByRole('button', { name: idCosting.pl.openUntagged })).toBeInTheDocument();
      noErrors();
      let view = renderAt('/cost-budget?tab=lines', <CostBudget />);
      await settled(idCosting.page.title);
      expect(await screen.findByText('JV-202611-0001')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /Terapkan ke 0 baris/ })).toBeDisabled();
      noErrors();
      view.unmount();
      view = renderAt('/cost-budget?tab=budgets&budget=b-1', <CostBudget />);
      await settled(idCosting.page.title);
      expect(await screen.findByText('111.1%')).toBeInTheDocument();
      expect(screen.getByText(idCosting.vs.over.EXPENSE)).toBeInTheDocument();
      noErrors();
      view.unmount();
    });

    it('Pemasok Disetujui: status efektif & dialog ubah dengan catatan wajib untuk pemasok diblokir', async () => {
      const user = userEvent.setup();
      renderAt('/approved-suppliers', <ApprovedSuppliers />);
      await settled(idSupplier.page.title);
      expect(screen.getByText(idSupplier.status.Expired)).toBeInTheDocument();
      expect(screen.getByText('Mutu tidak konsisten')).toBeInTheDocument();
      await user.click(screen.getAllByRole('button', { name: ITEM.name })[1]!);
      const dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText(idSupplier.dialog.notesHint.Blocked)).toBeInTheDocument();
      expect(within(dialog).getByDisplayValue('Mutu tidak konsisten')).toBeInTheDocument();
      noErrors();
    });

    it('Reservasi & Pick List: ketersediaan negatif ditandai dan pick list menampilkan saran lokasi', async () => {
      renderAt('/stock-reservations', <StockReservations />);
      await settled(idReservation.page.title);
      expect(await screen.findByText('-10')).toBeInTheDocument();
      noErrors();
      const view = renderAt('/stock-reservations?tab=pick-lists&pl=pl-9', <StockReservations />);
      await settled(idReservation.page.title);
      expect(await screen.findByText('A-01 · L-001 (50)')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: idReservation.pick.savePicked })).toBeInTheDocument();
      expect(screen.getByRole('spinbutton', { name: /Kuantitas terambil/ })).toHaveValue(50);
      noErrors();
      view.unmount();
    });

    it('Harga & Batas Kredit: status kredit, dialog syarat pelanggan, dan form daftar harga bertingkat', async () => {
      const user = userEvent.setup();
      const view = renderAt('/sales-pricing', <SalesPricing />);
      await settled(idPricing.page.title);
      expect(screen.getByText(idPricing.credit.status.hold)).toBeInTheDocument();
      await user.click(await screen.findByRole('button', { name: 'PT Pelanggan Uji' }));
      const dialog = await screen.findByRole('dialog');
      expect(within(dialog).getByText(idPricing.credit.dialog.description)).toBeInTheDocument();
      expect(within(dialog).getByDisplayValue('Giro tolak')).toBeInTheDocument();
      expect(within(dialog).getByDisplayValue('1000000')).toBeInTheDocument();
      noErrors();
      view.unmount();

      renderAt('/sales-pricing?tab=lists', <SalesPricing />);
      await settled(idPricing.page.title);
      expect(screen.getByText(idPricing.lists.status.Expired)).toBeInTheDocument();
      await user.click(await screen.findByRole('button', { name: 'Harga VIP' }));
      expect(await screen.findByText(idPricing.lists.dialogDescription)).toBeInTheDocument();
      // Dua tingkat harga dari detail daftar termuat ke form.
      await waitFor(() => expect(screen.getByDisplayValue('11500')).toBeInTheDocument());
      expect(screen.getByDisplayValue('12000')).toBeInTheDocument();
      noErrors();
    });
  });
});
