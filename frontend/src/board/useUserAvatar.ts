import { useEffect, useState } from 'react';
import { getUserAvatar } from '../services/api';
import { withRetries } from '../services/http';
import type { Id } from '../types/api';

// One request per account per session, however many cards it is on; the object URLs live as long as the page.
const cache = new Map<string, Promise<string | null>>();

const LOAD_ATTEMPTS = 3;

export function clearAvatarCache() {
  for (const pending of cache.values()) {
    pending.then((url) => {
      if (url && url.startsWith('blob:')) URL.revokeObjectURL(url);
    });
  }
  cache.clear();
}

function load(userId: Id): Promise<string | null> {
  const key = String(userId);
  const known = cache.get(key);
  if (known) return known;
  const pending = withRetries(() => getUserAvatar(userId), LOAD_ATTEMPTS).catch(() => {
    if (cache.get(key) === pending) cache.delete(key);
    return null;
  });
  cache.set(key, pending);
  return pending;
}

export default function useUserAvatar(userId: Id | null | undefined, hasAvatar?: boolean): string | null {
  const [url, setUrl] = useState<string | null>(null);

  useEffect(() => {
    if (userId === undefined || userId === null || hasAvatar === false) return undefined;
    let live = true;
    load(userId).then((loaded) => {
      if (live) setUrl(loaded || null);
    });
    return () => {
      live = false;
    };
  }, [userId, hasAvatar]);

  return hasAvatar === false ? null : url;
}
