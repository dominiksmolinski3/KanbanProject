/**
 * @jest-environment node
 */
import { memoryArchive } from '../../crypto/archive';
import { createDeviceVault } from '../../crypto/deviceVault';
import { createMessagingEngine, type Lock, type MessagingEngine } from '../../crypto/engine';
import {
  historyBackupKey,
  mergeHistory,
  MAX_ITEMS_PER_CONVERSATION,
  openHistoryBackup,
  sealHistoryBackup,
} from '../../crypto/historyBackup';
import { memoryKeyStore } from '../../crypto/keyStore';
import type { HistoryItem, Payload } from '../../crypto/payload';

const serial: Lock = (work) => work();
const RECOVERY_KEY = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789ABCDEFGHJKLMNPQR';

interface Browser {
  engine: MessagingEngine;
}

async function browser(recovery?: { publicKey: Uint8Array; wrappedPrivate: Uint8Array }):
  Promise<Browser & { recovery: { publicKey: Uint8Array; wrappedPrivate: Uint8Array } }> {
  const store = memoryKeyStore();
  const vault = createDeviceVault(store);
  let wrapped = recovery;
  if (wrapped) {
    await vault.restoreWithRecoveryKey(RECOVERY_KEY, wrapped);
  } else {
    const identity = await vault.createIdentity();
    wrapped = { publicKey: identity.publicKey, wrappedPrivate: (await vault.wrapForRecovery(RECOVERY_KEY)).wrappedPrivate };
  }
  await vault.prepareDevice(3, 1);
  await vault.commitDevice(Math.floor(Math.random() * 1e6), 1);
  return { engine: createMessagingEngine(store, memoryArchive(), serial), recovery: wrapped };
}

const text = (id: string, body: string, ttl?: number): Payload => ({ t: 'text', id, text: body, ...(ttl ? { ttl } : {}) });

const item = (seq: number, id: string, body = id): HistoryItem => ({
  seq, id, senderId: 3, sentAt: new Date(seq * 1000).toISOString(), text: body, replyTo: null, editedAt: null,
  deleted: false, reactions: {},
});

describe('history backups', () => {
  test('another browser of the same account restores what the first one backed up', async () => {
    const first = await browser();
    await first.engine.recordSent(7, 1, text('a', 'hello'), 3, new Date().toISOString());
    await first.engine.recordSent(7, 2, text('b', 'world'), 3, new Date().toISOString());
    await first.engine.recordSent(9, 1, text('c', 'elsewhere'), 3, new Date().toISOString());

    const sealed = await first.engine.exportHistory([7, 9], null);
    const second = await browser(first.recovery);

    expect(await second.engine.importHistory(sealed, [7])).toBe(2);
    expect((await second.engine.readArchive(7, Infinity, 10)).map((message) => message.text)).toEqual(['hello', 'world']);
    expect(await second.engine.readArchive(9, Infinity, 10)).toEqual([]);
    expect(await second.engine.importHistory(sealed, [7])).toBe(0);
  });

  test('a disappearing message never goes into the backup', async () => {
    const first = await browser();
    await first.engine.recordSent(7, 1, text('a', 'stays'), 3, new Date().toISOString());
    await first.engine.recordSent(7, 2, text('b', 'goes', 3600), 3, new Date().toISOString());

    const second = await browser(first.recovery);
    await second.engine.importHistory(await first.engine.exportHistory([7], null), [7]);

    expect((await second.engine.readArchive(7, Infinity, 10)).map((message) => message.id)).toEqual(['a']);
  });

  test('a backup keeps what other browsers saved, and drops conversations this account has left', async () => {
    const first = await browser();
    await first.engine.recordSent(7, 1, text('a', 'from first'), 3, new Date().toISOString());
    const previous = await first.engine.exportHistory([7, 8], null);
    const other = await browser(first.recovery);
    await other.engine.recordSent(7, 2, text('b', 'from other'), 3, new Date().toISOString());
    await other.engine.recordSent(8, 1, text('c', 'left later'), 3, new Date().toISOString());

    const merged = await other.engine.exportHistory([7], previous);
    const third = await browser(first.recovery);
    await third.engine.importHistory(merged, [7, 8]);

    expect((await third.engine.readArchive(7, Infinity, 10)).map((message) => message.id)).toEqual(['a', 'b']);
    expect(await third.engine.readArchive(8, Infinity, 10)).toEqual([]);
  });

  test('another account cannot open the backup', async () => {
    const mine = await browser();
    await mine.engine.recordSent(7, 1, text('a', 'secret'), 3, new Date().toISOString());
    const sealed = await mine.engine.exportHistory([7], null);
    const stranger = await browser();

    await expect(stranger.engine.importHistory(sealed, [7])).rejects.toThrow();
  });

  test('a backup in an unknown format is refused before decrypting', async () => {
    const key = await historyBackupKey(new Uint8Array(48).fill(1));
    const sealed = await sealHistoryBackup(key, { savedAt: 'now', conversations: { 7: [item(1, 'a')] } });

    expect((await openHistoryBackup(key, sealed)).conversations[7]).toHaveLength(1);
    const altered = sealed.slice();
    altered[0] = 2;
    await expect(openHistoryBackup(key, altered)).rejects.toThrow('Unknown history backup format 2');
  });

  test('merging prefers this browser, orders by sequence and keeps only the newest items', () => {
    const merged = mergeHistory([item(2, 'b', 'edited here')], [item(2, 'b', 'old'), item(1, 'a')]);
    expect(merged.map((each) => each.text)).toEqual(['a', 'edited here']);

    const many = Array.from({ length: MAX_ITEMS_PER_CONVERSATION + 5 }, (_, index) => item(index + 1, `m${index}`));
    const kept = mergeHistory(many);
    expect(kept).toHaveLength(MAX_ITEMS_PER_CONVERSATION);
    expect(kept[0].seq).toBe(6);
  });
});
