import { HttpsError } from 'firebase-functions/v2/https';

export function isDocumentId(value) {
  if (typeof value !== 'string' || !value || value === '.' || value === '..' ||
      value !== value.trim() || /[/\u0000-\u001f\u007f]/u.test(value) || /^__.*__$/s.test(value)) return false;
  const bytes = Buffer.from(value, 'utf8');
  return bytes.length <= 1500 && bytes.toString('utf8') === value;
}

export function pairId(parentId, uid) {
  if (!isDocumentId(parentId) || !isDocumentId(uid)) {
    throw new HttpsError('invalid-argument', 'Invalid document ID.');
  }
  const id = `v1.${Buffer.from(parentId).toString('base64url')}.${Buffer.from(uid).toString('base64url')}`;
  if (id.length > 1500) throw new HttpsError('invalid-argument', 'The composite ID exceeds the document ID limit.');
  return id;
}
