import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { useMessages } from '../../context/MessagesContext';
import { MESSAGING_STATUS, useMessagingState } from '../devices/useMessagingKeys';
import { syncDue, syncHistoryBackup } from '../devices/historyBackupSync';

export const CHECK_EVERY_MS = 15 * 60 * 1000;

export default function HistoryBackupKeeper() {
  const { userId, conversations, loading, reloadArchive } = useMessages();
  const { status, thisDevice } = useMessagingState();
  const queryClient = useQueryClient();
  const running = useRef(false);
  const [tick, setTick] = useState(0);
  const backup = status.data?.historyBackup ?? null;
  const deviceId = thisDevice?.id ?? null;
  const ids = conversations.filter((each) => each.me.state === 'ACTIVE').map((each) => each.id);
  const idsKey = ids.join(',');

  useEffect(() => {
    const timer = setInterval(() => setTick((value) => value + 1), CHECK_EVERY_MS);
    return () => clearInterval(timer);
  }, []);

  useEffect(() => {
    if (userId === null || deviceId === null || loading || running.current || !syncDue(userId, deviceId, backup)) {
      return;
    }
    running.current = true;
    syncHistoryBackup({ userId, deviceId, conversationIds: idsKey ? idsKey.split(',').map(Number) : [] })
      .then(async (imported) => {
        if (imported) await reloadArchive();
        await queryClient.invalidateQueries({ queryKey: MESSAGING_STATUS });
      })
      .catch((error) => console.warn('[Messaging] Could not sync the history backup:', (error as Error).message))
      .finally(() => {
        running.current = false;
      });
  }, [userId, deviceId, loading, backup, idsKey, tick, reloadArchive, queryClient]);

  return null;
}
