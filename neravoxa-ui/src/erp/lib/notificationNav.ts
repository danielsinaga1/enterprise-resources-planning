// Route for a clicked notification. Approvals go to /approvals for Admin/Accountant, otherwise to
// the module's approval tab. GA/EAM types open the related WO / MR / document when the id is known.

export interface NotifItem {
  type: string;
  metadata?: any;
}

export function notificationLink(n: NotifItem, role: string | undefined): string | null {
  const meta = n.metadata ?? {};
  if (meta.link) return meta.link; // override eksplisit

  switch (n.type) {
    case 'approval_pending':
    case 'approval_approved':
    case 'approval_rejected':
    case 'approval_revision': {
      if (role === 'Admin' || role === 'Accountant') return '/approvals';
      // Pengaju non-admin → ke modul (tab approval ada di sana).
      return meta.documentType === 'ProductionRun' ? '/inventory' : '/purchase';
    }
    case 'invoice_overdue':
      return meta.invoiceType === 'purchase' ? '/purchase' : '/sales';
    case 'low_stock':
      return '/inventory';
    case 'quotation_expiring':
      return '/quotations';
    case 'payment_request_pending':
    case 'payment_request_approved':
    case 'payment_request_rejected':
    case 'payment_request_revision':
    case 'payment_request_paid':
    case 'payment_request_cancelled':
    case 'payment_request_settlement_due':
      return meta.paymentRequestId ? `/payment-requests/${encodeURIComponent(meta.paymentRequestId)}` : '/payment-requests';
    case 'cash_book_draft':
      return meta.draftId ? `/cash-book-drafts/${encodeURIComponent(meta.draftId)}` : '/cash-book-drafts';
    case 'guarantee_due':
      return '/project-guarantees';
    case 'po_overdue':
      return meta.purchaseOrderId ? `/purchase-orders?po=${encodeURIComponent(meta.purchaseOrderId)}` : '/purchase-orders';

    // GA / EAM
    case 'wo_overdue':
    case 'wo_assigned':
    case 'wo_completed':
      return meta.woId ? `/ga/maintenance?wo=${encodeURIComponent(meta.woId)}` : '/ga/maintenance';
    case 'maintenance_due':
      return `/ga/maintenance?tab=schedules&due=${meta.state === 'overdue' ? 'overdue' : 'dueSoon'}`;
    case 'mr_pending':
    case 'mr_approved':
    case 'mr_rejected':
      return meta.materialRequestId
        ? `/ga/material-requests?mr=${encodeURIComponent(meta.materialRequestId)}`
        : '/ga/material-requests';
    case 'calibration_due':
      return '/ga/equipment';
    case 'permit_issued':
      return meta.permitId ? `/ga/maintenance?tab=permits&permit=${encodeURIComponent(meta.permitId)}` : '/ga/maintenance?tab=permits';
    case 'condition_alarm':
      return meta.pointId ? `/ga/maintenance?tab=condition&point=${encodeURIComponent(meta.pointId)}` : '/ga/maintenance?tab=condition';
    case 'document_review':
    case 'document_rejected':
    case 'document_approved':
    case 'document_released':
      return meta.documentId ? `/documents?document=${encodeURIComponent(meta.documentId)}` : '/documents';
    case 'document_expiring':
      return meta.documentId ? `/ga/documents?doc=${encodeURIComponent(meta.documentId)}` : '/ga/documents';
    case 'rental_expiring':
      return '/ga/building';
    default:
      return null;
  }
}

export function currentUserRole(): string | undefined {
  try { return JSON.parse(localStorage.getItem('erp_user') || 'null')?.role; } catch { return undefined; }
}
