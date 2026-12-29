import { createContext, useCallback, useContext, useEffect, useMemo, useReducer, useRef, useState, type ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useAuth } from './AuthContext';
import { withMessage, withOwnDelivery, withOwnRead } from './messages/listUpdates';
import { CONVERSATIONS_KEY } from './messages/queryKeys';
import { createMessenger, isGone, LOG_UNVERIFIED, textPayload, type Messenger, type Sent, type SyncOutcome } from './messages/messenger';
import { messagesApi, type Conversation, type ConversationSettings, type MemberRole, type NewConversation } from '../services/messagesApi';
import { watchConversations, type ConversationEvent } from '../services/conversationEvents';
import { newMessageId, type FileRef } from '../crypto/payload';
import { downloadFile, uploadFiles } from './messages/files';
import type { ArchivedMessage } from '../crypto/engine';


const ARCHIVE_PAGE = 200;
const TYPING_MS = 5000;
const TYPING_THROTTLE_MS = 3000;
export const TRUST_CHECK_MS = 60_000;
export const LIST_MAX_AGE_MS = 5 * 60_000;

export type ThreadState = SyncOutcome | 'loading' | 'failed';

type Receipts = Record<string, { readSeq: number; deliveredSeq: number }>;

const receiptKey = (conversationId: number, userId: number) => `${conversationId}:${userId}`;

function withReceipts(conversation: Conversation, receipts: Receipts): Conversation {
  if (!conversation.members.some((member) => receipts[receiptKey(conversation.id, member.userId)])) return conversation;
  return {
    ...conversation,
    members: conversation.members.map((member) => {
      const receipt = receipts[receiptKey(conversation.id, member.userId)];
      return receipt ? {
        ...member,
        readSeq: Math.max(member.readSeq, receipt.readSeq),
        deliveredSeq: Math.max(member.deliveredSeq, receipt.deliveredSeq),
      } : member;
    }),
  };
}

interface ThreadsState {
  messages: Record<number, ArchivedMessage[]>;
  states: Record<number, ThreadState>;
}

type ThreadsAction =
  | { type: 'merge'; conversationId: number; items: ArchivedMessage[] }
  | { type: 'expire'; now: number }
  | { type: 'state'; conversationId: number; state: ThreadState };

const expired = (message: ArchivedMessage, now: number) => Boolean(message.expiresAt) && Date.parse(message.expiresAt as string) <= now;

function merge(current: ArchivedMessage[], items: ArchivedMessage[]): ArchivedMessage[] {
  const byId = new Map(current.map((message) => [message.id, message]));
  items.forEach((item) => byId.set(item.id, item));
  return [...byId.values()].sort((a, b) => a.seq - b.seq);
}

function threads(state: ThreadsState, action: ThreadsAction): ThreadsState {
  if (action.type === 'expire') {
    let changed = false;
    const messages: Record<number, ArchivedMessage[]> = {};
    for (const [conversationId, items] of Object.entries(state.messages)) {
      const kept = items.filter((message) => !expired(message, action.now));
      if (kept.length !== items.length) changed = true;
      messages[Number(conversationId)] = kept;
    }
    return changed ? { ...state, messages } : state;
  }
  if (action.type === 'merge') {
    if (!action.items.length && state.messages[action.conversationId]) return state;
    return {
      ...state,
      messages: { ...state.messages, [action.conversationId]: merge(state.messages[action.conversationId] ?? [], action.items) },
    };
  }
  return { ...state, states: { ...state.states, [action.conversationId]: action.state } };
}

export interface MessagesValue {
  enabled: boolean;
  userId: number | null;
  conversations: Conversation[];
  loading: boolean;
  unread: number;
  selected: Conversation | null;
  select: (conversationId: number | null) => void;
  messages: ArchivedMessage[];
  threadState: ThreadState;
  typing: number[];
  mentioned: number[];
  search: (query: string) => Promise<ArchivedMessage[]>;
  reloadArchive: () => Promise<void>;
  download: (file: FileRef) => Promise<Blob>;
  send: (text: string, replyTo: string | null, extras?: SendExtras) => Promise<void>;
  edit: (target: string, text: string) => Promise<void>;
  remove: (target: string) => Promise<void>;
  react: (target: string, emoji: string, on: boolean) => Promise<void>;
  notifyTyping: () => void;
  start: (request: NewConversation, name?: string) => Promise<Conversation>;
  accept: () => Promise<void>;
  decline: () => Promise<void>;
  leave: () => Promise<void>;
  block: (userId: number) => Promise<void>;
  configure: (settings: ConversationSettings) => Promise<void>;
  rename: (name: string) => Promise<void>;
  addMembers: (userIds: number[]) => Promise<void>;
  removeMember: (userId: number) => Promise<void>;
  setRole: (userId: number, role: MemberRole) => Promise<void>;
  nameOf: (conversation: Conversation) => string | null;
  verification: Messenger['verification'];
  setVerified: Messenger['setVerified'];
  trustPaused: boolean;
  resumeSending: () => Promise<void>;
}

export interface SendExtras {
  thread?: string | null;
  mentions?: number[];
  files?: File[];
}

const SEARCH_LIMIT = 50;
const EXPIRY_CHECK_MS = 15000;

const MessagesContext = createContext<MessagesValue | null>(null);

export function useUnreadMessages(): number {
  return useContext(MessagesContext)?.unread ?? 0;
}

export function useMessages(): MessagesValue {
  const value = useContext(MessagesContext);
  if (!value) throw new Error('useMessages must be used inside a MessagesProvider');
  return value;
}

interface MessagesProviderProps {
  children: ReactNode;
  messenger?: Messenger;
  initialConversationId?: number | null;
  enabled?: boolean;
}

export function MessagesProvider({ children, messenger: given, initialConversationId = null, enabled = true }: MessagesProviderProps) {
  const { user } = useAuth();
  const userId = user?.id ?? null;
  const queryClient = useQueryClient();
  const messenger = useMemo(() => given ?? createMessenger(undefined, userId ?? undefined), [given, userId]);
  const [selectedId, setSelectedId] = useState<number | null>(initialConversationId);
  const [state, dispatch] = useReducer(threads, { messages: {}, states: {} });
  const [typingNow, setTypingNow] = useState<Record<number, Record<number, number>>>({});
  const [groupNames, setGroupNames] = useState<Record<number, string | null>>({});
  const [trustPaused, setTrustPaused] = useState(false);
  const [rosterVersion, setRosterVersion] = useState(0);
  const trustChecked = useRef({ key: '', at: 0 });
  const lastTyping = useRef(0);
  const selectedRef = useRef(selectedId);
  selectedRef.current = selectedId;

  const listLoadedAt = useRef(0);
  const loadList = () => {
    listLoadedAt.current = Date.now();
    return messagesApi.list();
  };
  const list = useQuery({ queryKey: CONVERSATIONS_KEY, queryFn: loadList, enabled });
  const [receipts, setReceipts] = useState<Receipts>({});
  const conversations = useMemo(
    () => (list.data ?? []).map((conversation) => withReceipts(conversation, receipts)),
    [list.data, receipts],
  );
  const conversationsRef = useRef(conversations);
  conversationsRef.current = conversations;
  const selected = conversations.find((conversation) => conversation.id === selectedId) ?? null;

  const refreshList = useCallback(() => queryClient.invalidateQueries({ queryKey: CONVERSATIONS_KEY }), [queryClient]);

  const updateList = useCallback((change: (known: Conversation[]) => Conversation[] | null) => {
    const known = queryClient.getQueryData<Conversation[]>(CONVERSATIONS_KEY);
    // A load already under way may have read the server before this change, so it cannot be trusted to include it.
    const loading = queryClient.isFetching({ queryKey: CONVERSATIONS_KEY }) > 0;
    const usable = !loading && Date.now() - listLoadedAt.current < LIST_MAX_AGE_MS;
    const next = known && usable ? change(known) : null;
    if (next) queryClient.setQueryData(CONVERSATIONS_KEY, next);
    else void refreshList();
  }, [queryClient, refreshList]);

  const syncOne = useCallback(async (conversation: Conversation) => {
    try {
      const result = await messenger.sync(conversation);
      dispatch({ type: 'merge', conversationId: conversation.id, items: result.items });
      dispatch({ type: 'state', conversationId: conversation.id, state: result.outcome });
      return result;
    } catch (error) {
      dispatch({ type: 'state', conversationId: conversation.id, state: isGone(error) ? 'removed' : 'failed' });
      return null;
    }
  }, [messenger]);

  const markRead = useCallback((conversation: Conversation) => {
    if (conversation.lastSeq > conversation.me.readSeq && document.visibilityState !== 'hidden') {
      messagesApi.markRead(conversation.id, conversation.lastSeq)
        .then(() => updateList((known) => withOwnRead(known, conversation.id, conversation.lastSeq)), () => undefined);
    }
  }, [updateList]);

  const loaded = useRef(new Set<number>());
  const selectedKey = selected ? `${selected.id}:${selected.epoch}:${selected.lastSeq}` : null;

  useEffect(() => {
    const conversation = conversationsRef.current.find((each) => each.id === selectedRef.current);
    if (!conversation) {
      trustChecked.current = { key: '', at: 0 };
      return undefined;
    }
    let current = true;
    let trustTimer: ReturnType<typeof setTimeout> | undefined;
    const readPaused = async () => {
      const paused = await messenger.trustPaused().catch(() => false);
      if (current) setTrustPaused(paused);
    };
    const checkTrust = async () => {
      const key = `${conversation.id}:${conversation.epoch}:${rosterVersion}`;
      const wait = trustChecked.current.key === key ? trustChecked.current.at + TRUST_CHECK_MS - Date.now() : 0;
      if (wait > 0) {
        trustTimer = setTimeout(() => void checkTrust(), wait);
        return;
      }
      trustChecked.current = { key, at: Date.now() };
      const notices = await messenger.checkTrust(conversation).catch(() => []);
      if (notices.length) dispatch({ type: 'merge', conversationId: conversation.id, items: notices });
      await readPaused();
    };
    if (!loaded.current.has(conversation.id)) {
      loaded.current.add(conversation.id);
      dispatch({ type: 'state', conversationId: conversation.id, state: 'loading' });
      messenger.history(conversation.id, Infinity, ARCHIVE_PAGE)
        .then((items) => current && dispatch({ type: 'merge', conversationId: conversation.id, items }))
        .catch(() => undefined);
    }
    void syncOne(conversation).then(async (result) => {
      if (!current || !result || result.outcome !== 'synced') return;
      markRead(conversation);
      await readPaused();
      await checkTrust();
    });
    return () => {
      current = false;
      clearTimeout(trustTimer);
    };
  }, [selectedKey, rosterVersion, messenger, syncOne, markRead]);

  const delivering = useRef(new Set<number>());
  const [deliveryRound, setDeliveryRound] = useState(0);
  const behindKey = conversations
    .filter((each) => each.id !== selectedId && each.lastSeq > each.me.deliveredSeq)
    .map((each) => `${each.id}:${each.lastSeq}`)
    .join(',');

  useEffect(() => {
    const behind = conversationsRef.current
      .filter((each) => each.id !== selectedRef.current && each.lastSeq > each.me.deliveredSeq)
      .filter((each) => !delivering.current.has(each.id));
    behind.forEach((conversation) => {
      delivering.current.add(conversation.id);
      messenger.sync(conversation)
        .then((result) => {
          dispatch({ type: 'merge', conversationId: conversation.id, items: result.items });
          if (result.outcome === 'synced' && result.cursor > conversation.me.deliveredSeq) {
            return messagesApi.markDelivered(conversation.id, result.cursor)
              .then(() => updateList((known) => withOwnDelivery(known, conversation.id, result.cursor)));
          }
          return undefined;
        })
        .catch(() => undefined)
        .finally(() => {
          delivering.current.delete(conversation.id);
          const now = conversationsRef.current.find((each) => each.id === conversation.id);
          if (now && now.lastSeq > conversation.lastSeq) setDeliveryRound((round) => round + 1);
        });
    });
  }, [behindKey, deliveryRound, messenger, updateList]);

  const settling = useRef(new Set<number>());
  const pendingKey = conversations.filter((each) => each.needsCommit).map((each) => `${each.id}:${each.epoch}`).join(',');

  useEffect(() => {
    conversationsRef.current
      .filter((each) => each.needsCommit && !settling.current.has(each.id))
      .forEach((conversation) => {
        settling.current.add(conversation.id);
        messenger.settle(conversation)
          .then((result) => {
            if (!result) return undefined;
            dispatch({ type: 'merge', conversationId: conversation.id, items: result.items });
            return refreshList();
          })
          .catch(() => undefined)
          .finally(() => settling.current.delete(conversation.id));
      });
  }, [pendingKey, messenger, refreshList]);

  const handle = useCallback((event: ConversationEvent) => {
    const conversationId = event.conversationId;
    if (event.type === 'TYPING' && conversationId !== null && event.userId !== null) {
      setTypingNow((now) => ({ ...now, [conversationId]: { ...now[conversationId], [event.userId as number]: Date.now() } }));
      return;
    }
    if (event.type === 'MEMBERS') {
      messenger.forgetDirectory(conversationId ?? undefined);
      if (conversationId === null || conversationId === selectedRef.current) setRosterVersion((version) => version + 1);
    }
    if (event.type === 'WELCOME') {
      void messenger.acceptWelcomes().then(refreshList);
      return;
    }
    const { seq, type, userId: actor } = event;
    if (userId === null || conversationId === null || seq === null || actor === null) {
      void refreshList();
      return;
    }
    if (type === 'MESSAGE') {
      const at = new Date().toISOString();
      updateList((known) => withMessage(known, { conversationId, seq, senderId: actor, at }, userId));
      return;
    }
    if ((type === 'READ' || type === 'DELIVERED') && actor === userId) {
      updateList((known) => (type === 'READ' ? withOwnRead : withOwnDelivery)(known, conversationId, seq));
      return;
    }
    if (type === 'READ' || type === 'DELIVERED') {
      const key = receiptKey(conversationId, actor);
      setReceipts((known) => ({
        ...known,
        [key]: {
          readSeq: Math.max(known[key]?.readSeq ?? 0, type === 'READ' ? seq : 0),
          deliveredSeq: Math.max(known[key]?.deliveredSeq ?? 0, seq),
        },
      }));
      return;
    }
    void refreshList();
  }, [messenger, refreshList, updateList, userId]);

  useEffect(() => {
    if (userId === null || !enabled) return undefined;
    void messenger.acceptWelcomes().then((joined) => { if (joined.length) void refreshList(); }).catch(() => undefined);
    return watchConversations(handle, () => {
      void refreshList();
    });
  }, [userId, enabled, messenger, handle, refreshList]);

  useEffect(() => {
    const timer = setInterval(() => dispatch({ type: 'expire', now: Date.now() }), EXPIRY_CHECK_MS);
    return () => clearInterval(timer);
  }, []);

  useEffect(() => {
    const timer = setInterval(() => {
      setTypingNow((now) => {
        const cutoff = Date.now() - TYPING_MS;
        let changed = false;
        const next: Record<number, Record<number, number>> = {};
        for (const [conversationId, users] of Object.entries(now)) {
          const kept = Object.fromEntries(Object.entries(users).filter(([, at]) => at > cutoff));
          if (Object.keys(kept).length !== Object.keys(users).length) changed = true;
          if (Object.keys(kept).length) next[Number(conversationId)] = kept;
        }
        return changed ? next : now;
      });
    }, 1000);
    return () => clearInterval(timer);
  }, []);

  const groupsKey = conversations.filter((each) => each.kind === 'GROUP').map((each) => `${each.id}:${each.epoch}`).join(',');

  useEffect(() => {
    const groups = conversationsRef.current.filter((each) => each.kind === 'GROUP').map((each) => each.id);
    if (!groups.length) return;
    messenger.groupNames(groups).then((names) => setGroupNames((known) => ({ ...known, ...names }))).catch(() => undefined);
  }, [groupsKey, messenger]);

  const sendPayload = useCallback(async (payload: Parameters<Messenger['send']>[1]) => {
    const conversation = conversationsRef.current.find((each) => each.id === selectedRef.current);
    if (!conversation) return;
    let sent: Sent;
    try {
      sent = await messenger.send(conversation, payload);
    } catch (error) {
      if ((error as { code?: string }).code === LOG_UNVERIFIED) setTrustPaused(true);
      throw error;
    }
    const { items, seq, createdAt } = sent;
    dispatch({ type: 'merge', conversationId: conversation.id, items });
    updateList((known) => (userId === null ? null
      : withMessage(known, { conversationId: conversation.id, seq, senderId: userId, at: createdAt }, userId)));
  }, [messenger, updateList, userId]);

  const select = useCallback((conversationId: number | null) => setSelectedId(conversationId), []);

  const current = () => conversationsRef.current.find((each) => each.id === selectedRef.current) ?? null;

  const unread = conversations
    .filter((each) => each.me.state === 'ACTIVE' && !each.me.muted && !each.me.archived)
    .reduce((total, each) => total + each.unread, 0);

  const searchableKey = conversations.filter((each) => each.me.state === 'ACTIVE').map((each) => each.id)
    .sort((a, b) => a - b).join(',');

  const search = useCallback((query: string) => messenger.search(query,
    searchableKey.split(',').filter(Boolean).map(Number), SEARCH_LIMIT),
  [messenger, searchableKey]);

  const reloadArchive = useCallback(async () => {
    await Promise.all([...loaded.current].map(async (conversationId) => {
      const items = await messenger.history(conversationId, Infinity, ARCHIVE_PAGE).catch(() => []);
      dispatch({ type: 'merge', conversationId, items });
    }));
  }, [messenger]);

  const download = useCallback(async (file: FileRef) => {
    const conversation = conversationsRef.current.find((each) => each.id === selectedRef.current);
    if (!conversation) throw new Error('No conversation is open');
    return downloadFile(conversation.id, file);
  }, []);

  const mentioned = userId === null ? [] : conversations
    .filter((each) => each.me.state === 'ACTIVE' && each.unread > 0)
    .filter((each) => (state.messages[each.id] ?? []).some((message) => message.seq > each.me.readSeq
      && message.senderId !== userId && message.mentions?.includes(userId)))
    .map((each) => each.id);

  const value: MessagesValue = {
    enabled,
    userId,
    mentioned,
    search,
    reloadArchive,
    conversations,
    loading: enabled && list.isPending,
    unread,
    selected,
    select,
    messages: selected ? state.messages[selected.id] ?? [] : [],
    threadState: selected ? state.states[selected.id] ?? 'loading' : 'loading',
    typing: selected ? Object.keys(typingNow[selected.id] ?? {}).map(Number) : [],
    nameOf: (conversation) => groupNames[conversation.id] ?? null,
    verification: messenger.verification,
    setVerified: messenger.setVerified,
    trustPaused,
    resumeSending: async () => {
      await messenger.resumeSending();
      setTrustPaused(false);
    },
    download,
    send: async (text, replyTo, extras = {}) => {
      const conversation = current();
      if (!conversation) return;
      const files = extras.files?.length ? await uploadFiles(conversation.id, extras.files) : [];
      await sendPayload(textPayload(text, replyTo, {
        thread: extras.thread, mentions: extras.mentions, files, ttl: conversation.disappearAfter,
      }));
    },
    edit: (target, text) => sendPayload({ t: 'edit', id: newMessageId(), target, text }),
    remove: (target) => sendPayload({ t: 'delete', id: newMessageId(), target }),
    react: (target, emoji, on) => sendPayload({ t: 'react', id: newMessageId(), target, emoji, on }),
    notifyTyping: () => {
      const conversation = current();
      if (!conversation || Date.now() - lastTyping.current < TYPING_THROTTLE_MS) return;
      lastTyping.current = Date.now();
      messagesApi.typing(conversation.id).catch(() => undefined);
    },
    start: async (request, name) => {
      const conversation = await messagesApi.create(request);
      if (name) {
        await messenger.rename(conversation, name);
        setGroupNames((names) => ({ ...names, [conversation.id]: name }));
      }
      await refreshList();
      select(conversation.id);
      return conversation;
    },
    accept: async () => {
      const conversation = current();
      if (conversation) await messagesApi.accept(conversation.id);
      await refreshList();
    },
    decline: async () => {
      const conversation = current();
      if (!conversation || userId === null) return;
      await messagesApi.removeMember(conversation.id, userId);
      select(null);
      await refreshList();
    },
    leave: async () => {
      const conversation = current();
      if (!conversation || userId === null) return;
      await messagesApi.removeMember(conversation.id, userId);
      select(null);
      await refreshList();
    },
    block: async (blockedId) => {
      await messagesApi.block(blockedId);
      select(null);
      await refreshList();
    },
    configure: async (settings) => {
      const conversation = current();
      if (conversation) await messagesApi.update(conversation.id, settings);
      await refreshList();
    },
    rename: async (name) => {
      const conversation = current();
      if (!conversation) return;
      await messenger.rename(conversation, name);
      setGroupNames((names) => ({ ...names, [conversation.id]: name }));
      await refreshList();
    },
    addMembers: async (userIds) => {
      const conversation = current();
      if (conversation) await messagesApi.addMembers(conversation.id, userIds);
      messenger.forgetDirectory(conversation?.id);
      await refreshList();
    },
    removeMember: async (memberId) => {
      const conversation = current();
      if (conversation) await messagesApi.removeMember(conversation.id, memberId);
      messenger.forgetDirectory(conversation?.id);
      await refreshList();
    },
    setRole: async (memberId, role) => {
      const conversation = current();
      if (conversation) await messagesApi.setRole(conversation.id, memberId, role);
      await refreshList();
    },
  };

  return <MessagesContext.Provider value={value}>{children}</MessagesContext.Provider>;
}
