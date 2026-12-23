import { ApiError } from '../../services/apiError';
import {
  readSeen,
  SAVE_EVERY_MS,
  stopHistoryBackup,
  syncDue,
  syncHistoryBackup,
} from '../../components/devices/historyBackupSync';

const mockApi = {
  historyBackup: jest.fn(),
  saveHistoryBackup: jest.fn(),
  deleteHistoryBackup: jest.fn(),
};
jest.mock('../../services/cryptoApi', () => ({
  get cryptoApi() {
    return mockApi;
  },
}));

const mockVault = { importHistory: jest.fn(), exportHistory: jest.fn() };
jest.mock('../../crypto/client', () => ({ deviceVault: () => mockVault }));

const SEALED = new Uint8Array([1, 2, 3]);
const SAVED = new Uint8Array([9]);
const request = { userId: 5, deviceId: 31, conversationIds: [7, 8] };
const backup = (version: number) => ({ version, sizeBytes: 3, updatedAt: '2026-12-08T10:00:00Z' });

beforeEach(() => {
  localStorage.clear();
  jest.clearAllMocks();
  mockVault.exportHistory.mockResolvedValue(SEALED);
  mockVault.importHistory.mockResolvedValue(0);
});

test('a browser that never synced imports the backup, then saves a merged copy over that version', async () => {
  mockApi.historyBackup.mockResolvedValue({ version: 4, bytes: SAVED });
  mockVault.importHistory.mockResolvedValue(12);
  mockApi.saveHistoryBackup.mockResolvedValue(backup(5));

  expect(await syncHistoryBackup(request)).toBe(12);

  expect(mockVault.importHistory).toHaveBeenCalledWith(SAVED, [7, 8]);
  expect(mockVault.exportHistory).toHaveBeenCalledWith([7, 8], SAVED);
  expect(mockApi.saveHistoryBackup).toHaveBeenCalledWith(4, SEALED);
  expect(readSeen(5, 31)?.version).toBe(5);
});

test('the first save of an account starts from version 0', async () => {
  mockApi.historyBackup.mockResolvedValue(null);
  mockApi.saveHistoryBackup.mockResolvedValue(backup(1));

  await syncHistoryBackup({ ...request, save: true });

  expect(mockVault.importHistory).not.toHaveBeenCalled();
  expect(mockVault.exportHistory).toHaveBeenCalledWith([7, 8], null);
  expect(mockApi.saveHistoryBackup).toHaveBeenCalledWith(0, SEALED);
});

test('between saves a newer backup from another browser is only imported', async () => {
  mockApi.historyBackup.mockResolvedValue({ version: 1, bytes: SAVED });
  mockApi.saveHistoryBackup.mockResolvedValue(backup(2));
  await syncHistoryBackup(request);
  mockApi.historyBackup.mockResolvedValue({ version: 3, bytes: SAVED });

  await syncHistoryBackup(request);

  expect(mockApi.saveHistoryBackup).toHaveBeenCalledTimes(1);
  expect(readSeen(5, 31)?.version).toBe(3);
});

test('losing the race to another browser downloads its copy and tries once more', async () => {
  mockApi.historyBackup
    .mockResolvedValueOnce({ version: 1, bytes: SAVED })
    .mockResolvedValueOnce({ version: 2, bytes: SAVED });
  mockApi.saveHistoryBackup
    .mockRejectedValueOnce(new ApiError('conflict', { status: 409, code: 'HISTORY_BACKUP_CONFLICT' }))
    .mockResolvedValueOnce(backup(3));

  await syncHistoryBackup(request);

  expect(mockApi.saveHistoryBackup).toHaveBeenNthCalledWith(2, 2, SEALED);
  expect(readSeen(5, 31)?.version).toBe(3);
});

test('any other failure is passed on', async () => {
  mockApi.historyBackup.mockRejectedValue(new ApiError('down', { status: 503 }));

  await expect(syncHistoryBackup(request)).rejects.toThrow('down');
  expect(mockApi.historyBackup).toHaveBeenCalledTimes(1);
});

test('a sync is due when there is a backup this browser has not seen, or the last save is old', () => {
  expect(syncDue(5, 31, null)).toBe(false);
  expect(syncDue(5, 31, backup(1))).toBe(true);
  localStorage.setItem('kanban.historyBackup.5.31', JSON.stringify({ version: 1, savedAt: 1000 }));
  expect(syncDue(5, 31, backup(1), 1000 + SAVE_EVERY_MS - 1)).toBe(false);
  expect(syncDue(5, 31, backup(2), 1000)).toBe(true);
  expect(syncDue(5, 31, backup(1), 1000 + SAVE_EVERY_MS)).toBe(true);
  localStorage.setItem('kanban.historyBackup.5.31', '{not json');
  expect(readSeen(5, 31)).toBeNull();
});

test('turning the backup off deletes it and forgets what this browser saw', async () => {
  localStorage.setItem('kanban.historyBackup.5.31', JSON.stringify({ version: 1, savedAt: 1000 }));
  mockApi.deleteHistoryBackup.mockResolvedValue(true);

  await stopHistoryBackup(5, 31);

  expect(mockApi.deleteHistoryBackup).toHaveBeenCalled();
  expect(readSeen(5, 31)).toBeNull();
});

test('a background sync does not create a backup when none exists on the server', async () => {
  mockApi.historyBackup.mockResolvedValue(null);

  expect(await syncHistoryBackup(request)).toBe(0);

  expect(mockVault.exportHistory).not.toHaveBeenCalled();
  expect(mockApi.saveHistoryBackup).not.toHaveBeenCalled();
});

test('turning the backup off while a background sync is in flight does not resurrect it', async () => {
  let rejectSave!: (error: Error) => void;
  mockApi.historyBackup
    .mockResolvedValueOnce({ version: 1, bytes: SAVED })
    .mockResolvedValueOnce(null);
  mockApi.saveHistoryBackup.mockImplementationOnce(
    () => new Promise((_, reject) => { rejectSave = reject; }),
  );
  mockApi.deleteHistoryBackup.mockResolvedValue(true);

  const inFlight = syncHistoryBackup(request);
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
  await stopHistoryBackup(5, 31);
  rejectSave(new ApiError('conflict', { status: 409, code: 'HISTORY_BACKUP_CONFLICT' }));

  expect(await inFlight).toBe(0);
  expect(mockApi.saveHistoryBackup).toHaveBeenCalledTimes(1);
  expect(readSeen(5, 31)).toBeNull();
});
