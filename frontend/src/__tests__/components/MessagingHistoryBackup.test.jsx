import { act, fireEvent, render, screen, waitFor } from '../../test-utils/rtl';
import '@testing-library/jest-dom';
import MessagingHistoryBackup from '../../components/devices/MessagingHistoryBackup';
import HistoryBackupKeeper, { CHECK_EVERY_MS } from '../../components/messages/HistoryBackupKeeper';
import { useMessages } from '../../context/MessagesContext';
import { useMessagingState } from '../../components/devices/useMessagingKeys';
import { syncDue, syncHistoryBackup } from '../../components/devices/historyBackupSync';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key, options) => (options?.when ? `${key}:${options.when}` : key), i18n: { language: 'en' } }),
}));
jest.mock('../../context/MessagesContext', () => ({ useMessages: jest.fn() }));
jest.mock('../../components/devices/useMessagingKeys', () => ({ MESSAGING_STATUS: ['status'], useMessagingState: jest.fn() }));
jest.mock('../../components/devices/historyBackupSync', () => ({ syncDue: jest.fn(), syncHistoryBackup: jest.fn() }));

const saved = { version: 2, sizeBytes: 100, updatedAt: '2026-12-08T10:00:00Z' };

beforeEach(() => {
  jest.clearAllMocks();
});

describe('the history backup switch', () => {
  const messaging = (historyBackup) => ({
    historyBackup, startHistoryBackup: jest.fn().mockResolvedValue(), stopHistoryBackup: jest.fn().mockResolvedValue(),
  });

  test('is off until turned on', async () => {
    const off = messaging(null);
    render(<MessagingHistoryBackup messaging={off} />);

    expect(screen.queryByText(/devices.messaging.historyBackup.on/)).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'devices.messaging.historyBackup.enable' }));

    await waitFor(() => expect(off.startHistoryBackup).toHaveBeenCalled());
  });

  test('shows when it last saved and turns off only once confirmed', async () => {
    const on = messaging(saved);
    const confirm = jest.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
    render(<MessagingHistoryBackup messaging={on} />);

    expect(screen.getByText(/devices.messaging.historyBackup.on:/)).toBeInTheDocument();
    const button = screen.getByRole('button', { name: 'devices.messaging.historyBackup.disable' });
    fireEvent.click(button);
    expect(on.stopHistoryBackup).not.toHaveBeenCalled();
    fireEvent.click(button);

    await waitFor(() => expect(on.stopHistoryBackup).toHaveBeenCalled());
    confirm.mockRestore();
  });

  test('says so when the change fails', async () => {
    const off = messaging(null);
    off.startHistoryBackup.mockRejectedValue(new Error('storage down'));
    jest.spyOn(console, 'warn').mockImplementation(() => undefined);
    render(<MessagingHistoryBackup messaging={off} />);

    fireEvent.click(screen.getByRole('button', { name: 'devices.messaging.historyBackup.enable' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('devices.messaging.historyBackup.failed');
  });
});

describe('the background history backup', () => {
  const conversations = [
    { id: 7, me: { state: 'ACTIVE' } },
    { id: 8, me: { state: 'REQUEST' } },
  ];

  const mount = ({ backup = saved, reloadArchive = jest.fn().mockResolvedValue() } = {}) => {
    useMessages.mockReturnValue({ userId: 5, conversations, loading: false, reloadArchive });
    useMessagingState.mockReturnValue({ status: { data: { historyBackup: backup } }, thisDevice: { id: 31 } });
    render(<HistoryBackupKeeper />);
    return reloadArchive;
  };

  test('syncs active conversations when due and redraws what it imported', async () => {
    syncDue.mockReturnValue(true);
    syncHistoryBackup.mockResolvedValue(3);

    const reloadArchive = mount();

    await waitFor(() => expect(reloadArchive).toHaveBeenCalled());
    expect(syncHistoryBackup).toHaveBeenCalledWith({ userId: 5, deviceId: 31, conversationIds: [7] });
  });

  test('does nothing when no sync is due, and checks again later', async () => {
    jest.useFakeTimers();
    syncDue.mockReturnValue(false);
    syncHistoryBackup.mockResolvedValue(0);
    mount();
    expect(syncHistoryBackup).not.toHaveBeenCalled();

    syncDue.mockReturnValue(true);
    act(() => {
      jest.advanceTimersByTime(CHECK_EVERY_MS);
    });

    expect(syncHistoryBackup).toHaveBeenCalledTimes(1);
    jest.useRealTimers();
  });

  test('a failed sync is only logged', async () => {
    syncDue.mockReturnValue(true);
    syncHistoryBackup.mockRejectedValue(new Error('offline'));
    const warn = jest.spyOn(console, 'warn').mockImplementation(() => undefined);

    mount();

    await waitFor(() => expect(warn).toHaveBeenCalledWith('[Messaging] Could not sync the history backup:', 'offline'));
  });
});
