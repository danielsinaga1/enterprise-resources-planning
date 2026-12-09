/** Dokumen terkendali: tipe respons API /documents/** dan helper bersama. */
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import api from '@/lib/api';
import type { StatusTone } from '@/lib/status';

export const DOC_BASE = '/documents';
export const DOC_KEY = 'controlled-documents';
export const DOC_RELEASE_CAP = 'document.release';

export const DOC_CLASSES = ['SOP', 'WorkInstruction', 'Drawing', 'Specification', 'Form', 'Policy', 'Other'] as const;
export type DocClass = (typeof DOC_CLASSES)[number];
export const DOC_FILTERS = ['AwaitingMe', 'Released', 'Unreleased', 'Draft', 'InReview', 'Approved', 'ReviewDue', 'Obsolete'] as const;
export type RevisionStatus = 'Draft' | 'InReview' | 'Approved' | 'Released' | 'Superseded' | 'Obsolete';
export const LINK_TYPES = ['InventoryItem', 'GaAsset', 'Project', 'PurchaseContract', 'Party'] as const;
export type LinkType = (typeof LINK_TYPES)[number];

export const REVISION_TONE: Record<RevisionStatus, StatusTone> = {
  Draft: 'neutral',
  InReview: 'warning',
  Approved: 'info',
  Released: 'success',
  Superseded: 'neutral',
  Obsolete: 'neutral',
};

export interface DocumentRow {
  id: string;
  docNumber: string;
  title: string;
  docClass: DocClass;
  department: string | null;
  status: 'Active' | 'Obsolete';
  ownerUserId: string | null;
  ownerName: string | null;
  releasedRevision: string | null;
  releasedEffectiveDate: string | null;
  releasedAt: string | null;
  openRevisionId: string | null;
  openRevision: string | null;
  openStatus: RevisionStatus | null;
  nextReviewDate: string | null;
  reviewDue: boolean;
  linkCount: number;
  awaitingMe: boolean;
}

export interface DocumentListResponse {
  data: DocumentRow[];
  total: number;
  page: number;
  limit: number;
  summary: { released: number; draft: number; inReview: number; approved: number; reviewDue: number; awaitingMe: number };
}

export interface RevisionFile {
  id: string;
  fileName: string;
  fileSize: number;
  mimeType: string;
  uploadedAt: string;
  uploadedByName: string | null;
}

export interface RevisionReview {
  id: string;
  round: number;
  reviewerUserId: string;
  reviewerName: string;
  decision: 'Pending' | 'Approved' | 'Rejected';
  note: string | null;
  decidedAt: string | null;
}

export interface Revision {
  id: string;
  seq: number;
  revision: string;
  status: RevisionStatus;
  changeSummary: string | null;
  reviewRound: number;
  effectiveDate: string | null;
  submittedAt: string | null;
  submittedById: string | null;
  submittedByName: string | null;
  approvedAt: string | null;
  releasedAt: string | null;
  releasedByName: string | null;
  supersededAt: string | null;
  createdById: string | null;
  createdByName: string | null;
  createdAt: string;
  files: RevisionFile[];
  reviews: RevisionReview[];
}

export interface DocumentLink {
  id: string;
  objectType: LinkType;
  objectId: string;
  objectCode: string | null;
  objectName: string | null;
  notes: string | null;
}

export interface DocumentDetail extends DocumentRow {
  description: string | null;
  revisionScheme: 'Letter' | 'Number';
  reviewIntervalMonths: number | null;
  createdByName: string | null;
  createdAt: string;
  obsoletedAt: string | null;
  obsoletedByName: string | null;
  obsoleteReason: string | null;
  lastReviewedAt: string | null;
  lastReviewedByName: string | null;
  revisions: Revision[];
  links: DocumentLink[];
  canRelease: boolean;
  canEdit: boolean;
  me: string;
}

export function errorMessage(err: unknown, fallback: string): string {
  const data = (err as { response?: { data?: { error?: unknown } } })?.response?.data;
  return typeof data?.error === 'string' ? data.error : fallback;
}

export const documentKey = (id: string) => [DOC_KEY, 'detail', id] as const;

export function useDocument(id: string | null) {
  return useQuery({
    queryKey: documentKey(id ?? ''),
    queryFn: async () => (await api.get<DocumentDetail>(`${DOC_BASE}/${id}`)).data,
    enabled: !!id,
  });
}

export function useReviewerOptions(enabled = true) {
  return useQuery({
    queryKey: [DOC_KEY, 'reviewers'],
    queryFn: async () => (await api.get<Array<{ id: string; name: string; username: string }>>(`${DOC_BASE}/reviewer-options`)).data,
    staleTime: 60_000,
    enabled,
  });
}

/** Unduh berkas revisi (blob) dengan nama aslinya. */
export async function downloadFile(docId: string, revId: string, file: RevisionFile, failed: string): Promise<void> {
  try {
    const res = await api.get(`${DOC_BASE}/${docId}/revisions/${revId}/files/${file.id}`, { responseType: 'blob' });
    const url = URL.createObjectURL(res.data as Blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = file.fileName;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
  } catch {
    toast.error(failed);
  }
}

export function fileSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1).replace('.', ',')} MB`;
}

export function todayIso(): string {
  const d = new Date();
  const pad = (x: number) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}
