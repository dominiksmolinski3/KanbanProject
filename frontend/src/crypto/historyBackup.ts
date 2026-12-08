import { buffer, concat, utf8 } from './bytes';
import { open, seal } from './keys';
import type { HistoryItem } from './payload';

const FORMAT = 1;
const KEY_INFO = utf8('KanbanProject history backup v1');
const SEAL_LABEL = utf8('KanbanProject history backup');

export const MAX_ITEMS_PER_CONVERSATION = 5000;

export interface HistoryBackupContents {
  savedAt: string;
  conversations: Record<string, HistoryItem[]>;
}

export class HistoryBackupFormatError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'HistoryBackupFormatError';
  }
}

export async function historyBackupKey(identityPkcs8: Uint8Array): Promise<CryptoKey> {
  const base = await crypto.subtle.importKey('raw', buffer(identityPkcs8), 'HKDF', false, ['deriveKey']);
  return crypto.subtle.deriveKey(
    { name: 'HKDF', hash: 'SHA-256', salt: new ArrayBuffer(0), info: buffer(KEY_INFO) },
    base, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
}

async function transform(bytes: Uint8Array, stream: CompressionStream | DecompressionStream): Promise<Uint8Array> {
  const piped = new Blob([buffer(bytes)]).stream().pipeThrough(stream);
  return new Uint8Array(await new Response(piped).arrayBuffer());
}

const associated = () => concat(SEAL_LABEL, new Uint8Array([FORMAT]));

export async function sealHistoryBackup(key: CryptoKey, contents: HistoryBackupContents): Promise<Uint8Array> {
  const packed = await transform(utf8(JSON.stringify(contents)), new CompressionStream('gzip'));
  return concat(new Uint8Array([FORMAT]), await seal(key, packed, associated()));
}

export async function openHistoryBackup(key: CryptoKey, sealed: Uint8Array): Promise<HistoryBackupContents> {
  if (sealed[0] !== FORMAT) {
    throw new HistoryBackupFormatError(`Unknown history backup format ${sealed[0]}`);
  }
  const packed = await open(key, sealed.subarray(1), associated());
  const contents = JSON.parse(new TextDecoder().decode(await transform(packed, new DecompressionStream('gzip'))));
  if (!contents || typeof contents.conversations !== 'object' || contents.conversations === null) {
    throw new HistoryBackupFormatError('The history backup has no conversations');
  }
  return contents as HistoryBackupContents;
}

export function mergeHistory(local: HistoryItem[], saved: HistoryItem[] = []): HistoryItem[] {
  const byId = new Map<string, HistoryItem>();
  for (const item of saved) byId.set(item.id, item);
  for (const item of local) byId.set(item.id, item);
  return [...byId.values()]
    .filter((item) => !item.expiresAt)
    .sort((a, b) => a.seq - b.seq)
    .slice(-MAX_ITEMS_PER_CONVERSATION);
}
