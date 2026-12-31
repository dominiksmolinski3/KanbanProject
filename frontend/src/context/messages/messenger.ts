import { ApiError } from '../../services/apiError';
import { messagesApi, type Conversation } from '../../services/messagesApi';
import { deviceVault, type WorkerClient } from '../../crypto/client';
import { CLASSIC_SUITE, HYBRID_SUITE, isStronger, SUITES } from '../../crypto/constants';
import { readLocalDevice, type LocalDevice } from '../../crypto/keyStore';
import { randomBytes, toBase64 } from '../../crypto/bytes';
import type { ArchivedMessage, ContactKeys, DirectoryMember, GroupStatus, NoticeCode } from '../../crypto/engine';
import type { KeyLogEntry } from '../../crypto/keyLog';
import { newMessageId, type FileRef, type Payload } from '../../crypto/payload';
import { safetyNumber } from '../../crypto/safetyNumber';

const ATTEMPTS = 3;
const DAY_MS = 24 * 60 * 60 * 1000;
const GROUP_ID_BYTES = 16;

export type SyncOutcome = 'synced' | 'waiting' | 'removed';

export interface SyncResult {
  outcome: SyncOutcome;
  items: ArchivedMessage[];
  cursor: number;
}

type Pulled = Omit<SyncResult, 'items'>;

const suiteOf = (conversation: Conversation) => conversation.suite ?? CLASSIC_SUITE;

const isOutdated = (conversation: Conversation, status: GroupStatus) =>
  status.suite !== null && isStronger(suiteOf(conversation), status.suite);

export const LOG_UNVERIFIED = 'LOG_UNVERIFIED';

const isStale = (error: unknown) => error instanceof ApiError && error.code === 'STALE_EPOCH';

export const isGone = (error: unknown) => error instanceof ApiError && error.status === 404;

export interface Sent {
  items: ArchivedMessage[];
  seq: number;
  createdAt: string;
}

export interface Messenger {
  device(): Promise<LocalDevice | null>;
  acceptWelcomes(): Promise<number[]>;
  sync(conversation: Conversation): Promise<SyncResult>;
  settle(conversation: Conversation): Promise<SyncResult | null>;
  send(conversation: Conversation, payload: Payload): Promise<Sent>;
  rename(conversation: Conversation, name: string): Promise<void>;
  checkTrust(conversation: Conversation): Promise<ArchivedMessage[]>;
  trustPaused(): Promise<boolean>;
  resumeSending(): Promise<void>;
  forgetDirectory(conversationId?: number): void;
  directory(conversationId: number): Promise<DirectoryMember[]>;
  history(conversationId: number, beforeSeq: number, limit: number): Promise<ArchivedMessage[]>;
  groupNames(conversationIds: number[]): Promise<Record<number, string | null>>;
  search(query: string, conversationIds: number[], limit: number): Promise<ArchivedMessage[]>;
  verification(conversationId: number, otherId: number): Promise<Verification | null>;
  setVerified(otherId: number, identityKey: string, verified: boolean): Promise<void>;
}

export interface Verification {
  digits: string;
  identityKey: string;
  verified: boolean;
}

export function createMessenger(vault: WorkerClient = deviceVault(), userId?: number,
  readDevice: () => Promise<LocalDevice | null> = () => readLocalDevice()): Messenger {
  const directories = new Map<number, Promise<DirectoryMember[]>>();
  const running = new Map<number, Promise<unknown>>();
  const unseen = new Map<number, ArchivedMessage[]>();
  const consideredForMove = new Map<number, DirectoryMember[]>();
  let accepting: Promise<unknown> = Promise.resolve();

  const device = async () => {
    const local = await readDevice();
    return local && (userId === undefined || local.userId === userId) ? local : null;
  };

  const requireDevice = async () => {
    const local = await device();
    if (!local) throw new Error('This browser has no messaging device');
    return local;
  };

  const directory = (conversationId: number) => {
    let found = directories.get(conversationId);
    if (!found) {
      found = messagesApi.directory(conversationId);
      found.catch(() => directories.delete(conversationId));
      directories.set(conversationId, found);
    }
    return found;
  };

  const exclusive = <T>(conversationId: number, work: () => Promise<T>): Promise<T> => {
    const previous = running.get(conversationId) ?? Promise.resolve();
    const next = previous.catch(() => undefined).then(work);
    running.set(conversationId, next);
    return next;
  };

  // Sending, committing and joining pull too, and what they pulled is handed over by the next sync.
  const handOver = (conversationId: number, pulled: Pulled): SyncResult => {
    const items = unseen.get(conversationId) ?? [];
    unseen.delete(conversationId);
    return { ...pulled, items };
  };

  async function pull(conversationId: number, local: LocalDevice): Promise<Pulled> {
    for (;;) {
      const status = await vault.groupStatus(conversationId);
      const page = await messagesApi.messages(conversationId, status.cursor);
      if (!page.length) return { outcome: 'synced', cursor: status.cursor };
      const received = await vault.receiveMessages(conversationId, page, await directory(conversationId),
        local.deviceId);
      unseen.set(conversationId, [...(unseen.get(conversationId) ?? []), ...received.items]);
      if (received.removed) return { outcome: 'removed', cursor: received.cursor };
      if (page.length < 100) return { outcome: 'synced', cursor: received.cursor };
    }
  }

  function sinceFor(conversation: Conversation, ownerId: number, existing: Set<number>): string | null | undefined {
    if (existing.has(ownerId)) {
      return conversation.members.find((member) => member.userId === ownerId)?.joinedAt ?? null;
    }
    if (conversation.historyVisibility === 'ALL') return null;
    if (conversation.historyVisibility === 'DAYS_30') return new Date(Date.now() - 30 * DAY_MS).toISOString();
    return undefined;
  }

  async function identityReplacedSince(userId: number, joinedAt: string | undefined): Promise<boolean> {
    if (!joinedAt) return false;
    const joined = Date.parse(joinedAt);
    for (let after = 0;;) {
      const page = await messagesApi.keyLog(userId, after);
      if (page.some((entry) => entry.change === 'IDENTITY' && Date.parse(entry.at) > joined)) return true;
      if (!page.length) return false;
      after = page[page.length - 1].id;
    }
  }

  async function shareHistory(conversation: Conversation, local: LocalDevice, welcomed: number[], directoryNow: DirectoryMember[],
    rosterBefore: string[]) {
    const owners = new Map<number, number>();
    for (const member of directoryNow) {
      for (const each of member.devices) owners.set(each.id, member.userId);
    }
    const existing = new Set(rosterBefore.map((credential) => Number(/^u(\d+)\./.exec(credential)?.[1])));
    const replaced = new Map<number, boolean>();
    const bySince = new Map<string | null, number[]>();
    for (const deviceId of welcomed) {
      const ownerId = owners.get(deviceId);
      if (ownerId === undefined) continue;
      if (!replaced.has(ownerId)) {
        replaced.set(ownerId, await identityReplacedSince(ownerId,
          conversation.members.find((member) => member.userId === ownerId)?.joinedAt));
      }
      if (replaced.get(ownerId)) continue;
      const since = sinceFor(conversation, ownerId, existing);
      if (since === undefined) continue;
      bySince.set(since, [...(bySince.get(since) ?? []), deviceId]);
    }
    for (const [since, deviceIds] of bySince) {
      const credentials = await vault.credentialsOf(directoryNow, deviceIds);
      for (const chunk of await vault.historyFor(conversation.id, since, credentials)) {
        await post(conversation, local, chunk);
      }
    }
  }

  async function everyoneCanMove(conversation: Conversation, members: DirectoryMember[]): Promise<boolean> {
    // A server that names no suite would not record the new one.
    if (conversation.suite === undefined || !isStronger(HYBRID_SUITE, conversation.suite)) return false;
    const [all, ready] = await Promise.all([vault.liveDeviceIds(members), vault.liveDeviceIds(members, HYBRID_SUITE)]);
    return ready.length === all.length;
  }

  async function commit(conversation: Conversation, local: LocalDevice,
    { name, replace = false }: { name?: string; replace?: boolean } = {}): Promise<boolean> {
    const status = await vault.groupStatus(conversation.id);
    const members = await directory(conversation.id);
    const founding = replace || !status.hasGroup || isOutdated(conversation, status);
    const groupId = replace ? toBase64(randomBytes(GROUP_ID_BYTES)) : conversation.groupId;
    const foundingSuite = async () => replace || await everyoneCanMove(conversation, members) ? HYBRID_SUITE : suiteOf(conversation);
    const suite = founding ? await foundingSuite() : status.suite ?? CLASSIC_SUITE;
    const wanted = founding
      ? await vault.liveDeviceIds(members, suite)
      : (await vault.planChanges(conversation.id, members)).addDeviceIds;
    const claimed = wanted.length ? await messagesApi.claim(conversation.id, wanted, suite) : [];
    const prepared = await vault.prepareCommit(conversation.id, members, {
      groupId: founding ? groupId : undefined,
      suite,
      keyPackages: claimed,
      name,
    });
    try {
      const posted = await messagesApi.commit(conversation.id, {
        deviceId: local.deviceId,
        epoch: prepared.epoch,
        suite: prepared.suite,
        body: prepared.commit,
        welcome: prepared.welcome,
        welcomeDeviceIds: prepared.welcomeDeviceIds,
        ...(replace ? { replaces: { epoch: status.epoch, groupId } } : {}),
      });
      await vault.confirmCommit(conversation.id, posted.seq, posted.createdAt);
      if (!founding && prepared.welcomeDeviceIds.length) {
        await pull(conversation.id, local);
        await shareHistory(conversation, local, prepared.welcomeDeviceIds, members, status.roster);
      }
      return true;
    } catch (error) {
      await vault.discardCommit(conversation.id);
      if (isStale(error)) return false;
      throw error;
    }
  }

  // Only a sender moves a conversation: if every reader tried, each attempt would use up a key package per device.
  async function moveToHybrid(conversation: Conversation, local: LocalDevice) {
    const status = await vault.groupStatus(conversation.id);
    // A device still missing from this group is added first, because that is what sends it the history.
    if (!status.hasGroup || status.suite === HYBRID_SUITE || await needsChanges(conversation)) return;
    const members = await directory(conversation.id);
    if (consideredForMove.get(conversation.id) === members) return;
    consideredForMove.set(conversation.id, members);
    if (!await everyoneCanMove(conversation, members)) return;
    try {
      if (await commit(conversation, local, { replace: true })) await pull(conversation.id, local);
    } catch (error) {
      console.warn('[Messaging] Could not move a conversation to the hybrid suite:', (error as Error).message);
    }
  }

  async function needsChanges(conversation: Conversation): Promise<boolean> {
    if (conversation.needsCommit) return true;
    const plan = await vault.planChanges(conversation.id, await directory(conversation.id));
    return plan.addDeviceIds.length > 0 || plan.removals > 0;
  }

  async function post(conversation: Conversation, local: LocalDevice, payload: Payload): Promise<Sent> {
    const encrypted = await vault.encryptPayload(conversation.id, payload);
    const posted = await messagesApi.post(conversation.id, { deviceId: local.deviceId, ...encrypted });
    const items = await vault.recordSent(conversation.id, posted.seq, payload, local.userId, posted.createdAt);
    return { items, seq: posted.seq, createdAt: posted.createdAt };
  }

  async function syncNow(conversation: Conversation): Promise<Pulled> {
    const local = await requireDevice();
    if (!SUITES.includes(suiteOf(conversation))) return { outcome: 'waiting', cursor: 0 };
    let status = await vault.groupStatus(conversation.id);
    const lacksGroup = () => !status.hasGroup || isOutdated(conversation, status);
    const waiting: Pulled = { outcome: 'waiting', cursor: status.cursor };
    if (lacksGroup()) {
      if (status.hasGroup) await pull(conversation.id, local);
      await acceptWelcomes();
      status = await vault.groupStatus(conversation.id);
    }
    if (lacksGroup()) {
      if (conversation.epoch !== 0) return waiting;
      await commit(conversation, local);
      status = await vault.groupStatus(conversation.id);
      if (lacksGroup()) return waiting;
    }
    return pull(conversation.id, local);
  }

  // The new group replaces the stored one, and nothing sent to the old group can be read after that.
  async function finishOldGroup(conversationId: number, welcomeSeq: number, local: LocalDevice) {
    const status = await vault.groupStatus(conversationId);
    if (status.hasGroup && status.cursor < welcomeSeq) await pull(conversationId, local);
  }

  const acceptWelcomes = (): Promise<number[]> => {
    const next = accepting.catch(() => undefined).then(acceptNow);
    accepting = next;
    return next;
  };

  async function acceptNow(): Promise<number[]> {
    const local = await device();
    if (!local) return [];
    const joined: number[] = [];
    for (const welcome of await messagesApi.welcomes(local.deviceId)) {
      let rejected = false;
      try {
        const members = await messagesApi.directory(welcome.conversationId);
        directories.set(welcome.conversationId, Promise.resolve(members));
        await finishOldGroup(welcome.conversationId, welcome.seq, local);
        try {
          await vault.acceptWelcome(welcome.conversationId, welcome.seq, welcome.body, members);
          joined.push(welcome.conversationId);
        } catch (error) {
          console.warn('[Messaging] Could not join from a welcome:', (error as Error).message);
          const status = await vault.groupStatus(welcome.conversationId);
          rejected = !status.hasGroup || status.cursor < welcome.seq
            || isOutdated(await messagesApi.get(welcome.conversationId), status);
        }
      } catch (error) {
        console.warn('[Messaging] Could not read a welcome:', (error as Error).message);
        if (!isGone(error)) continue;
      }
      await messagesApi.dropWelcome(local.deviceId, welcome.id, rejected);
    }
    return joined;
  }

  async function withRetries<T>(conversation: Conversation, attempt: (current: Conversation) => Promise<T | null>): Promise<T> {
    let current = conversation;
    for (let tried = 1; ; tried++) {
      const result = await attempt(current);
      if (result !== null) return result;
      if (tried >= ATTEMPTS) throw new ApiError('The conversation kept changing', { status: 409, code: 'STALE_EPOCH' });
      directories.delete(current.id);
      current = await messagesApi.get(current.id);
      await syncNow(current);
    }
  }

  const logForked = async (contacts: ContactKeys[], own: { userId: number; log: KeyLogEntry[] }): Promise<boolean> => {
    try {
      let head = await messagesApi.logHead();
      if (!head) return false;
      const current = head;
      if (contacts.some((contact) => contact.log.some((entry) => entry.treeSize != null && entry.treeSize !== current.treeSize))) {
        head = await messagesApi.logHead() ?? head;
      }
      const [keys, stored] = await Promise.all([messagesApi.logKeys(), vault.logHeadSize()]);
      const consistency = stored > 0 && stored < head.treeSize
        ? await messagesApi.logConsistency(stored, head.treeSize) : null;
      const claims = (await vault.logClaims()).filter((claim) => claim.s < head.treeSize).slice(0, 8);
      const claimProofs = await Promise.all(claims.map((claim) => messagesApi.logConsistency(claim.s, head.treeSize)));
      const verdict = await vault.checkLog({
        head, keys, consistency, claimProofs,
        entries: [...contacts, { userId: own.userId, log: own.log }]
          .flatMap((contact) => contact.log.map((entry) => ({ userId: contact.userId, entry }))),
      });
      return verdict === 'forked';
    } catch {
      return false;
    }
  };

  const noticeCodes = (codes: NoticeCode[], userIdOf: number | null) => codes.map((code) => ({ code, userId: userIdOf }));

  return {
    device,

    acceptWelcomes,

    sync: (conversation) => exclusive(conversation.id, async () => handOver(conversation.id, await syncNow(conversation))),

    settle: (conversation) => exclusive(conversation.id, async () => {
      const local = await requireDevice();
      if (!(await vault.groupStatus(conversation.id)).hasGroup) return null;
      let synced = await syncNow(conversation);
      if (synced.outcome === 'synced') {
        directories.delete(conversation.id);
        if (await needsChanges(await messagesApi.get(conversation.id)) && await commit(conversation, local)) {
          synced = await pull(conversation.id, local);
        }
      }
      return handOver(conversation.id, synced);
    }),

    send: (conversation, payload) => exclusive(conversation.id, async () => {
      if (await vault.logPaused()) {
        throw new ApiError('Contact keys cannot be verified right now', { status: 409, code: LOG_UNVERIFIED });
      }
      const local = await requireDevice();
      if ((await syncNow(conversation)).outcome === 'waiting') {
        throw new ApiError('This device has not been added to the conversation yet', { status: 409, code: 'NOT_IN_GROUP' });
      }
      await moveToHybrid(conversation, local);
      return withRetries(conversation, async (current) => {
        if (await needsChanges(current) && !await commit(current, local)) return null;
        try {
          return await post(current, local, payload);
        } catch (error) {
          if (isStale(error)) return null;
          throw error;
        }
      });
    }),

    rename: (conversation, name) => exclusive(conversation.id, async () => {
      const local = await requireDevice();
      if ((await vault.groupStatus(conversation.id)).hasGroup || conversation.epoch !== 0) {
        await syncNow(conversation);
      }
      await withRetries(conversation, async (current) => ((await commit(current, local, { name })) ? true : null));
    }),

    async checkTrust(conversation) {
      const local = await device();
      if (!local) return [];
      const members = await directory(conversation.id);
      const others = members.filter((member) => member.userId !== local.userId);
      const pins = await vault.pins(others.map((member) => member.userId));
      const contacts = await Promise.all(others.map(async (member) => {
        const pin = pins.find((each) => each.userId === member.userId);
        return {
          userId: member.userId,
          identityKey: member.identityKey,
          identityKeyMlDsa: member.identityKeyMlDsa,
          log: await messagesApi.keyLog(member.userId, pin?.logId ?? 0),
        };
      }));
      const ownLog = await messagesApi.keyLog(local.userId, await vault.ownLogPosition(local.userId)).catch(() => []);
      const ownNotices = await vault.checkOwnLog(local.userId, ownLog);
      const results = await vault.checkContacts(contacts);
      const codes: { code: NoticeCode; userId: number | null }[] = [
        ...noticeCodes(ownNotices, local.userId),
        ...results.flatMap((result) => noticeCodes(result.notices, result.userId)),
      ];
      if (await logForked(contacts, { userId: local.userId, log: ownLog })) codes.push({ code: 'log-forked', userId: null });
      return codes.length ? vault.addNotices(conversation.id, codes, new Date().toISOString()) : [];
    },

    trustPaused: () => vault.logPaused(),

    resumeSending: () => vault.resumeAfterFork(),

    forgetDirectory(conversationId) {
      if (conversationId === undefined) directories.clear(); else directories.delete(conversationId);
    },

    directory,

    history: (conversationId, beforeSeq, limit) => vault.readArchive(conversationId, beforeSeq, limit),

    search: (query, conversationIds, limit) => vault.search(query, conversationIds, limit),

    async groupNames(conversationIds) {
      if (!await device()) return {};
      const statuses = await Promise.all(conversationIds.map((id) => vault.groupStatus(id)));
      return Object.fromEntries(conversationIds.map((id, index) => [id, statuses[index].name]));
    },

    async verification(conversationId, otherId) {
      const local = await device();
      if (!local) return null;
      const members = await directory(conversationId);
      const me = members.find((member) => member.userId === local.userId);
      const them = members.find((member) => member.userId === otherId);
      const mine = me?.identityKey;
      const theirs = them?.identityKey;
      if (!mine || !theirs) return null;
      const [pin] = await vault.pins([otherId]);
      return {
        digits: safetyNumber(
          { userId: local.userId, identityKey: mine, identityKeyMlDsa: me?.identityKeyMlDsa },
          { userId: otherId, identityKey: theirs, identityKeyMlDsa: them?.identityKeyMlDsa },
        ),
        identityKey: theirs,
        verified: pin.verified && pin.identityKey === theirs
          && (!pin.identityKeyMlDsa || pin.identityKeyMlDsa === them?.identityKeyMlDsa),
      };
    },

    setVerified: (otherId, identityKey, verified) => vault.setVerified(otherId, identityKey, verified),
  };
}

export interface TextExtras {
  thread?: string | null;
  mentions?: number[];
  ttl?: number | null;
  files?: FileRef[];
}

export const textPayload = (text: string, replyTo: string | null, extras: TextExtras = {}): Payload => ({
  t: 'text', id: newMessageId(), text,
  ...(replyTo ? { replyTo } : {}),
  ...(extras.thread ? { thread: extras.thread } : {}),
  ...(extras.mentions?.length ? { mentions: extras.mentions } : {}),
  ...(extras.ttl ? { ttl: extras.ttl } : {}),
  ...(extras.files?.length ? { files: extras.files } : {}),
});
