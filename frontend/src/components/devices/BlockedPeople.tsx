import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { BLOCKS_KEY, CONTACTS_KEY } from '../../context/messages/queryKeys';
import { messagesApi, type BlockedPerson } from '../../services/messagesApi';

export default function BlockedPeople({ enabled }: { enabled: boolean }) {
  const { t, i18n } = useTranslation();
  const queryClient = useQueryClient();
  const blocked = useQuery({ queryKey: BLOCKS_KEY, queryFn: messagesApi.blocks, enabled, retry: false });
  const [unblocking, setUnblocking] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);

  if (!enabled || !blocked.data?.length) return null;

  const unblock = async (person: BlockedPerson) => {
    setUnblocking(person.userId);
    setError(null);
    try {
      await messagesApi.unblock(person.userId);
      queryClient.setQueryData<BlockedPerson[]>(BLOCKS_KEY,
        (current) => (current ?? []).filter((each) => each.userId !== person.userId));
      await queryClient.invalidateQueries({ queryKey: CONTACTS_KEY });
    } catch (failure) {
      setError((failure as Error).message || t('devices.blocked.error'));
    } finally {
      setUnblocking(null);
    }
  };

  return (
    <section className="page-panel blocked-people" aria-labelledby="blocked-people-heading">
      <h2 className="page-panel-title" id="blocked-people-heading">{t('devices.blocked.title')}</h2>
      <p className="page-lede">{t('devices.blocked.intro')}</p>
      <ul className="blocked-people-list">
        {blocked.data.map((person) => (
          <li key={person.userId} className="blocked-person">
            <span className="blocked-person-name">{person.name}</span>
            <span className="blocked-person-since">
              {t('devices.blocked.since', {
                date: new Date(person.createdAt).toLocaleDateString(i18n.language, { dateStyle: 'medium' }),
              })}
            </span>
            <button type="button" className="btn btn-secondary btn-sm" disabled={unblocking !== null}
              onClick={() => void unblock(person)}>
              {t('devices.blocked.unblock')}
            </button>
          </li>
        ))}
      </ul>
      {error && <p className="messages-error" role="alert">{error}</p>}
    </section>
  );
}
