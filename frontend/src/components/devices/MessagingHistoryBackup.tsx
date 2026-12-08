import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import Icon from '../Icon';
import type { useMessagingKeys } from './useMessagingKeys';

type Messaging = Pick<ReturnType<typeof useMessagingKeys>, 'historyBackup' | 'startHistoryBackup' | 'stopHistoryBackup'>;

export default function MessagingHistoryBackup({ messaging }: { messaging: Messaging }) {
  const { t, i18n } = useTranslation();
  const [pending, setPending] = useState(false);
  const [failed, setFailed] = useState(false);
  const { historyBackup } = messaging;

  const change = async (turnOn: boolean) => {
    if (!turnOn && !window.confirm(t('devices.messaging.historyBackup.confirmOff'))) return;
    setPending(true);
    setFailed(false);
    try {
      await (turnOn ? messaging.startHistoryBackup() : messaging.stopHistoryBackup());
    } catch (failure) {
      console.warn('[Messaging] Could not change the history backup:', failure);
      setFailed(true);
    } finally {
      setPending(false);
    }
  };

  const savedAt = historyBackup ? new Date(historyBackup.updatedAt) : null;

  return (
    <div className="messaging-history-backup">
      <h3 className="messaging-subtitle">{t('devices.messaging.historyBackup.title')}</h3>
      <p className="messaging-caption">{t('devices.messaging.historyBackup.body')}</p>
      {savedAt && (
        <p className="messaging-ready">
          <Icon name="check" size="sm" />
          {t('devices.messaging.historyBackup.on', {
            when: Number.isNaN(savedAt.getTime()) ? '—' : savedAt.toLocaleString(i18n.language),
          })}
        </p>
      )}
      {failed && (
        <p className="messaging-error" role="alert">
          {t('devices.messaging.historyBackup.failed')}
        </p>
      )}
      <div className="messaging-actions">
        <button type="button" className="btn btn-secondary btn-sm" disabled={pending}
          onClick={() => void change(!historyBackup)}>
          {t(historyBackup ? 'devices.messaging.historyBackup.disable' : 'devices.messaging.historyBackup.enable')}
        </button>
      </div>
    </div>
  );
}
