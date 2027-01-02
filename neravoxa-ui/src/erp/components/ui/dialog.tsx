import { erpPortalContainer } from '@/lib/portal';
import * as React from 'react';
import * as DialogPrimitive from '@radix-ui/react-dialog';
import { useFocusScopeBranch } from '@radix-ui/react-focus-scope';
import { cva, type VariantProps } from 'class-variance-authority';
import { X } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { cn } from '@/lib/utils';
import { closeButtonClass, overlayClass } from './styles';

function CloseLabel() {
  const { t } = useTranslation('common');
  return <span className="sr-only">{t('actions.close')}</span>;
}

export const Dialog = DialogPrimitive.Root;
export const DialogTrigger = DialogPrimitive.Trigger;
export const DialogPortal = DialogPrimitive.Portal;
export const DialogClose = DialogPrimitive.Close;


export const DialogOverlay = React.forwardRef<
  React.ElementRef<typeof DialogPrimitive.Overlay>,
  React.ComponentPropsWithoutRef<typeof DialogPrimitive.Overlay>
>(({ className, ...props }, ref) => (
  <DialogPrimitive.Overlay ref={ref} className={cn(overlayClass, className)} {...props} />
));
DialogOverlay.displayName = DialogPrimitive.Overlay.displayName;

const dialogContentVariants = cva(
  [
    'fixed left-1/2 top-1/2 z-[var(--z-modal)] grid w-[calc(100vw-2rem)] -translate-x-1/2 -translate-y-1/2 gap-4',
    'max-h-[calc(100dvh-2rem)] overflow-y-auto rounded-xl border border-border bg-card p-6 text-card-foreground shadow-[var(--shadow-3)]',
    'duration-200 data-[state=open]:animate-in data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=open]:fade-in-0 data-[state=closed]:zoom-out-95 data-[state=open]:zoom-in-95',
  ].join(' '),
  {
    variants: {
      size: {
        sm: 'max-w-[420px]',
        md: 'max-w-[560px]',
        lg: 'max-w-[800px]',
        doc: 'max-w-[min(1200px,calc(100vw-3rem))]',
      },
    },
    defaultVariants: { size: 'md' },
  },
);

export interface DialogContentProps
  extends React.ComponentPropsWithoutRef<typeof DialogPrimitive.Content>,
    VariantProps<typeof dialogContentVariants> {
  /** Hide the built-in close button (e.g. when the footer has its own). */
  hideClose?: boolean;
}

const TABBABLE =
  'button:not([disabled]), [href], input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

/** Fokus ke elemen pertama yang bisa di-tab; diulang per frame sampai cabang focus scope induk aktif (maks. ±10 frame). */
function focusFirstWhenReady(content: HTMLElement, attempts = 10) {
  if (!content.isConnected) return;
  (content.querySelector<HTMLElement>(TABBABLE) ?? content).focus();
  if (!content.contains(document.activeElement) && attempts > 0) {
    const next = () => focusFirstWhenReady(content, attempts - 1);
    if (typeof window.requestAnimationFrame === 'function') window.requestAnimationFrame(next);
    else window.setTimeout(next, 16);
  }
}

export const DialogContent = React.forwardRef<React.ElementRef<typeof DialogPrimitive.Content>, DialogContentProps>(
  ({ className, children, size, hideClose = false, onOpenAutoFocus, ...props }, forwardedRef) => {
    // Dialog bertumpuk (mis. ConfirmDialog beralasan di atas dialog detail): daftarkan konten ini sebagai cabang focus
    // scope dialog induk. Radix menghentikan sementara (pause) trap induk lewat stack global, tetapi induk bisa terlepas
    // dari stack itu (remove tertunda setelah efeknya berjalan ulang — terpicu mis. oleh Popover OptionPicker di dalamnya).
    // Tanpa cabang ini trap induk merebut fokus dari isian dialog anak sehingga pengguna tidak bisa mengetik.
    // Pada dialog tingkat atas tidak ada scope induk, jadi pendaftaran ini tidak berbuat apa-apa.
    const [node, setNode] = React.useState<HTMLDivElement | null>(null);
    useFocusScopeBranch(node);
    const ref = React.useCallback(
      (el: HTMLDivElement | null) => {
        setNode(el);
        if (typeof forwardedRef === 'function') forwardedRef(el);
        else if (forwardedRef) forwardedRef.current = el;
      },
      [forwardedRef],
    );
    // Cabang di atas baru berlaku setelah render berikutnya, sedangkan autofocus Radix berjalan saat dialog terpasang —
    // pada dialog bertumpuk fokus awal itu direbut kembali oleh induk. Tunda autofocus sampai cabang aktif.
    const handleOpenAutoFocus = (event: Event) => {
      onOpenAutoFocus?.(event);
      if (event.defaultPrevented) return;
      const content = event.currentTarget as HTMLElement;
      const opener = document.activeElement;
      const nested = opener instanceof Element && !content.contains(opener) && !!opener.closest('[role="dialog"], [role="alertdialog"]');
      if (!nested) return;
      event.preventDefault();
      focusFirstWhenReady(content);
    };
    return (
      <DialogPortal container={erpPortalContainer()}>
        <DialogOverlay />
        <DialogPrimitive.Content ref={ref} className={cn(dialogContentVariants({ size }), className)} onOpenAutoFocus={handleOpenAutoFocus} {...props}>
          {children}
          {!hideClose && (
            <DialogPrimitive.Close className={closeButtonClass}>
              <X className="size-4" aria-hidden />
              <CloseLabel />
            </DialogPrimitive.Close>
          )}
        </DialogPrimitive.Content>
      </DialogPortal>
    );
  },
);
DialogContent.displayName = DialogPrimitive.Content.displayName;

export const DialogHeader = ({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) => (
  <div className={cn('flex flex-col gap-1.5 pr-8 text-left', className)} {...props} />
);
DialogHeader.displayName = 'DialogHeader';

export const DialogFooter = ({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) => (
  <div className={cn('flex flex-col-reverse gap-2 sm:flex-row sm:justify-end', className)} {...props} />
);
DialogFooter.displayName = 'DialogFooter';

export const DialogTitle = React.forwardRef<
  React.ElementRef<typeof DialogPrimitive.Title>,
  React.ComponentPropsWithoutRef<typeof DialogPrimitive.Title>
>(({ className, ...props }, ref) => (
  <DialogPrimitive.Title
    ref={ref}
    className={cn('font-heading text-lg font-semibold leading-7 text-foreground', className)}
    {...props}
  />
));
DialogTitle.displayName = DialogPrimitive.Title.displayName;

export const DialogDescription = React.forwardRef<
  React.ElementRef<typeof DialogPrimitive.Description>,
  React.ComponentPropsWithoutRef<typeof DialogPrimitive.Description>
>(({ className, ...props }, ref) => (
  <DialogPrimitive.Description ref={ref} className={cn('text-sm text-muted-foreground', className)} {...props} />
));
DialogDescription.displayName = DialogPrimitive.Description.displayName;
