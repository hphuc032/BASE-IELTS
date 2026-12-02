export const receiptReferencePrefix = "base-ielts-staff-receipt:";

export function clearReceiptReferences(keepActor?: string) {
  try {
    const keep = keepActor === undefined ? undefined : receiptReferencePrefix + keepActor + ":";
    Object.keys(sessionStorage).filter(key => key.startsWith(receiptReferencePrefix) && (!keep || !key.startsWith(keep)))
      .forEach(key => sessionStorage.removeItem(key));
  } catch {
    // Receipt references can also be entered manually.
  }
}
