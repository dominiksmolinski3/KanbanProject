import { deviceVault } from '../../crypto/client';
import { ApiError } from '../../services/apiError';
import { cryptoApi, type HistoryBackupStatus } from '../../services/cryptoApi';

export const SAVE_EVERY_MS = 6 * 60 * 60 * 1000;

interface Seen {
  version: number;
  savedAt: number;
}

const seenKey = (userId: number, deviceId: number) => `kanban.historyBackup.${userId}.${deviceId}`;

export function readSeen(userId: number, deviceId: number): Seen | null {
  try {
    const seen = JSON.parse(localStorage.getItem(seenKey(userId, deviceId)) ?? 'null');
    return seen && typeof seen.version === 'number' && typeof seen.savedAt === 'number' ? seen : null;
  } catch {
    return null;
  }
}

const writeSeen = (userId: number, deviceId: number, seen: Seen) =>
  localStorage.setItem(seenKey(userId, deviceId), JSON.stringify(seen));

export const forgetSeen = (userId: number, deviceId: number) => localStorage.removeItem(seenKey(userId, deviceId));

export function syncDue(userId: number, deviceId: number, backup: HistoryBackupStatus | null | undefined,
  now = Date.now()): boolean {
  if (!backup) return false;
  const seen = readSeen(userId, deviceId);
  return !seen || seen.version !== backup.version || now - seen.savedAt >= SAVE_EVERY_MS;
}

export interface SyncRequest {
  userId: number;
  deviceId: number;
  conversationIds: number[];
  save?: boolean;
}

async function attempt({ userId, deviceId, conversationIds, save }: SyncRequest): Promise<number> {
  const vault = deviceVault();
  const current = await cryptoApi.historyBackup();
  const imported = current ? await vault.importHistory(current.bytes, conversationIds) : 0;
  const seen = readSeen(userId, deviceId);
  const due = save || !seen || Date.now() - seen.savedAt >= SAVE_EVERY_MS;
  if (!due) {
    writeSeen(userId, deviceId, { version: current?.version ?? 0, savedAt: seen.savedAt });
    return imported;
  }
  const sealed = await vault.exportHistory(conversationIds, current?.bytes ?? null);
  const saved = await cryptoApi.saveHistoryBackup(current?.version ?? 0, sealed);
  writeSeen(userId, deviceId, { version: saved.version, savedAt: Date.now() });
  return imported;
}

export async function syncHistoryBackup(request: SyncRequest): Promise<number> {
  try {
    return await attempt(request);
  } catch (error) {
    if (error instanceof ApiError && error.code === 'HISTORY_BACKUP_CONFLICT') {
      return attempt(request);
    }
    throw error;
  }
}

export async function stopHistoryBackup(userId: number, deviceId: number): Promise<void> {
  await cryptoApi.deleteHistoryBackup();
  forgetSeen(userId, deviceId);
}
