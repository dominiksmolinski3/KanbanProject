import { buffer, concat, fromBase64, utf8 } from './bytes';
import { mlDsaHolds } from './keys';

const LEAF_LABEL = utf8('KanbanProject key log leaf v1');
const HEAD_ED25519 = utf8('KanbanProject key log head v1 Ed25519');
const HEAD_ML_DSA = utf8('KanbanProject key log head v1 ML-DSA-65');

export interface SignedHead {
  treeSize: number;
  rootHash: string;
  signedAt: string;
  keyId: string;
  signature: string;
  signatureMlDsa: string;
}

export interface LogKey {
  keyId: string;
  publicKey: string;
  publicKeyMlDsa: string;
  addedAt: string;
}

export interface ConsistencyProof {
  from: number;
  to: number;
  proof: string[];
}

const sha256 = async (...parts: Uint8Array[]) =>
  new Uint8Array(await crypto.subtle.digest('SHA-256', buffer(concat(...parts))));

const same = (one: Uint8Array, other: Uint8Array) =>
  one.length === other.length && one.every((byte, index) => byte === other[index]);

const int32 = (value: number) => {
  const bytes = new Uint8Array(4);
  new DataView(bytes.buffer).setInt32(0, value);
  return bytes;
};

const int64 = (value: number) => {
  const bytes = new Uint8Array(8);
  new DataView(bytes.buffer).setBigInt64(0, BigInt(value));
  return bytes;
};

const inner = (left: Uint8Array, right: Uint8Array) => sha256(new Uint8Array([1]), left, right);

export const leafHash = (userId: number, entryHash: Uint8Array) =>
  sha256(new Uint8Array([0]), LEAF_LABEL, int32(userId), entryHash);

export async function inclusionHolds(
  leaf: Uint8Array, index: number, size: number, proof: Uint8Array[], root: Uint8Array,
): Promise<boolean> {
  if (!Number.isSafeInteger(index) || !Number.isSafeInteger(size) || index < 0 || index >= size) return false;
  let fn = BigInt(index);
  let sn = BigInt(size - 1);
  let current = leaf;
  for (const sibling of proof) {
    if (sn === 0n) return false;
    if ((fn & 1n) === 1n || fn === sn) {
      current = await inner(sibling, current);
      if ((fn & 1n) === 0n) {
        while ((fn & 1n) === 0n && fn !== 0n) {
          fn >>= 1n;
          sn >>= 1n;
        }
      }
    } else {
      current = await inner(current, sibling);
    }
    fn >>= 1n;
    sn >>= 1n;
  }
  return sn === 0n && same(current, root);
}

export async function consistencyHolds(
  from: number, to: number, proof: Uint8Array[], fromRoot: Uint8Array, toRoot: Uint8Array,
): Promise<boolean> {
  if (!Number.isSafeInteger(from) || !Number.isSafeInteger(to) || from < 1 || from > to) return false;
  if (from === to) return proof.length === 0 && same(fromRoot, toRoot);
  const path = from & (from - 1) ? proof : [fromRoot, ...proof];
  if (path.length === 0) return false;
  let fn = BigInt(from - 1);
  let sn = BigInt(to - 1);
  while ((fn & 1n) === 1n) {
    fn >>= 1n;
    sn >>= 1n;
  }
  let fr = path[0];
  let tr = path[0];
  for (const sibling of path.slice(1)) {
    if (sn === 0n) return false;
    if ((fn & 1n) === 1n || fn === sn) {
      fr = await inner(sibling, fr);
      tr = await inner(sibling, tr);
      if ((fn & 1n) === 0n) {
        while ((fn & 1n) === 0n && fn !== 0n) {
          fn >>= 1n;
          sn >>= 1n;
        }
      }
    } else {
      tr = await inner(tr, sibling);
    }
    fn >>= 1n;
    sn >>= 1n;
  }
  return sn === 0n && same(fr, fromRoot) && same(tr, toRoot);
}

export const headMessage = (treeSize: number, root: Uint8Array, signedAtMillis: number) =>
  concat(int64(treeSize), root, int64(signedAtMillis));

async function edHolds(publicKey: Uint8Array, signature: Uint8Array, payload: Uint8Array): Promise<boolean> {
  try {
    const key = await crypto.subtle.importKey('raw', buffer(publicKey), 'Ed25519', false, ['verify']);
    return await crypto.subtle.verify('Ed25519', key, buffer(signature), buffer(payload));
  } catch {
    return false;
  }
}

export async function headSignedBy(head: SignedHead, key: LogKey): Promise<boolean> {
  if (head.keyId !== key.keyId) return false;
  const millis = Date.parse(head.signedAt);
  if (!Number.isFinite(millis)) return false;
  const message = headMessage(head.treeSize, fromBase64(head.rootHash), millis);
  return await edHolds(fromBase64(key.publicKey), fromBase64(head.signature), concat(HEAD_ED25519, message))
    && mlDsaHolds(fromBase64(key.publicKeyMlDsa), fromBase64(head.signatureMlDsa), concat(HEAD_ML_DSA, message));
}
