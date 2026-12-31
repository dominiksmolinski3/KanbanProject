/**
 * @jest-environment node
 */
import { keyLogVectors } from '../../testFixtures/keyLogVectors';
import { memoryArchive } from '../../crypto/archive';
import { CLASSIC_SUITE, HYBRID_SUITE, isStronger } from '../../crypto/constants';
import { fromBase64, toBase64, utf8 } from '../../crypto/bytes';
import { createDeviceVault } from '../../crypto/deviceVault';
import { createMessagingEngine, type DirectoryMember, type Lock, type ServerMessage } from '../../crypto/engine';
import { memoryKeyStore, type LocalDevice } from '../../crypto/keyStore';
import type { WorkerClient } from '../../crypto/client';
import type { KeyLogEntry } from '../../crypto/keyLog';
import type { LogKey, SignedHead } from '../../crypto/logProof';
import { ApiError } from '../../services/apiError';
import type { Conversation, HistoryVisibility } from '../../services/messagesApi';
import { createMessenger, isGone, textPayload, type Messenger } from '../../context/messages/messenger';

const serial: Lock = (work) => work();

interface FakeDevice {
  userId: number;
  deviceId: number;
  messenger: Messenger;
  entry: DirectoryMember['devices'][number];
  identityKey: string;
  packages: { suite: number; data: string }[];
}

class FakeServer {
  epoch = 0;
  suite: number | undefined = CLASSIC_SUITE;
  groupId = toBase64(utf8('group-7'));
  needsCommit = false;
  messages: ServerMessage[] = [];
  welcomes: { id: number; deviceId: number; conversationId: number; seq: number; body: string }[] = [];
  devices: FakeDevice[] = [];
  holders = new Set<number>();
  memberIds: number[] = [];
  joinedAt: Record<number, string> = {};
  historyVisibility: HistoryVisibility = 'JOINED';
  keyLogs: Record<number, KeyLogEntry[]> = {};
  logHead: SignedHead | null = null;
  logKeys: LogKey[] = [];
  logDown = false;
  refuseNextPost = false;
  nextWelcome = 1;

  conversation(): Conversation {
    return {
      id: 7, kind: 'GROUP', boardId: null, boardName: null, groupId: this.groupId, epoch: this.epoch, suite: this.suite,
      needsCommit: this.needsCommit, historyVisibility: this.historyVisibility, whoCanAdd: 'MEMBERS', disappearAfter: null,
      lastSeq: this.messages.length, createdAt: '2026-11-19T10:00:00Z', lastActivityAt: '2026-11-19T10:00:00Z',
      unread: 0, me: { role: 'ADMIN', state: 'ACTIVE', joinedSeq: 1, deliveredSeq: 0, readSeq: 0, muted: false, pinned: false,
        archived: false },
      members: this.memberIds.map((userId) => ({ userId, name: `user ${userId}`, hasAvatar: false, role: 'MEMBER',
        state: 'ACTIVE', joinedAt: this.joinedAt[userId] ?? '2026-11-19T10:00:00Z', joinedSeq: 1, deliveredSeq: 0,
        readSeq: 0 })),
    };
  }

  directory(): DirectoryMember[] {
    return this.memberIds.map((userId) => {
      const owned = this.devices.filter((device) => device.userId === userId);
      return { userId, identityKey: owned.at(-1)?.identityKey ?? null, devices: owned.map((device) => device.entry) };
    });
  }

  replaceDevice(old: FakeDevice) {
    old.entry.revoked = true;
    this.welcomes = this.welcomes.filter((welcome) => welcome.deviceId !== old.deviceId);
    this.needsCommit = true;
    this.restartIfOrphaned();
  }

  restartIfOrphaned() {
    if (this.devices.some((device) => this.holders.has(device.deviceId) && !device.entry.revoked)) return;
    this.epoch = 0;
    this.holders.clear();
  }

  everyoneIsReady() {
    this.devices.forEach((device) => {
      device.entry.suites = [CLASSIC_SUITE, HYBRID_SUITE];
    });
  }

  startOver(suite: number) {
    this.epoch = 0;
    this.suite = suite;
    this.groupId = toBase64(utf8(`group-7, suite ${suite}`));
    this.everyoneIsReady();
    this.holders.clear();
  }

  stale() {
    return new ApiError('stale', { status: 409, code: 'STALE_EPOCH' });
  }

  api = {
    get: async () => this.conversation(),
    directory: async () => this.directory(),
    claim: async (_id: number, deviceIds: number[], suite: number) => this.devices
      .filter((device) => deviceIds.includes(device.deviceId) && device.packages.some((each) => each.suite === suite))
      .map((device) => {
        const [taken] = device.packages.splice(device.packages.findIndex((each) => each.suite === suite), 1);
        return { deviceId: device.deviceId, userId: device.userId, keyPackage: taken.data };
      }),
    commit: async (_id: number, body: { deviceId: number; epoch: number; suite: number; body: string; welcome: string | null;
      welcomeDeviceIds: number[]; replaces?: { epoch: number; groupId: string } }) => {
      if (body.replaces) {
        const reached = [body.deviceId, ...body.welcomeDeviceIds];
        if (body.replaces.epoch !== this.epoch || this.needsCommit || !isStronger(body.suite, this.suite!)
          || this.devices.some((device) => !device.entry.revoked && !reached.includes(device.deviceId))) throw this.stale();
        this.epoch = 0;
        this.groupId = body.replaces.groupId;
        this.holders.clear();
      }
      const recorded = this.suite ?? CLASSIC_SUITE;
      if (body.epoch !== this.epoch || (body.suite !== recorded && (this.epoch || !isStronger(body.suite, recorded)))) throw this.stale();
      if (this.suite !== undefined) this.suite = body.suite;
      this.epoch++;
      this.needsCommit = false;
      const seq = this.messages.length + 1;
      const sender = this.devices.find((device) => device.deviceId === body.deviceId)!;
      this.messages.push({ seq, epoch: body.epoch, kind: 'COMMIT', senderId: sender.userId, senderDeviceId: body.deviceId,
        body: body.body, createdAt: new Date(seq * 1000).toISOString() });
      [body.deviceId, ...body.welcomeDeviceIds].forEach((deviceId) => this.holders.add(deviceId));
      body.welcomeDeviceIds.forEach((deviceId) => this.welcomes.push(
        { id: this.nextWelcome++, deviceId, conversationId: 7, seq, body: body.welcome! }));
      return { seq, epoch: this.epoch, createdAt: new Date(seq * 1000).toISOString() };
    },
    post: async (_id: number, body: { deviceId: number; epoch: number; suite: number; body: string }) => {
      if (this.refuseNextPost) {
        this.refuseNextPost = false;
        throw this.stale();
      }
      if (body.epoch !== this.epoch || body.suite !== (this.suite ?? CLASSIC_SUITE) || this.needsCommit) throw this.stale();
      const seq = this.messages.length + 1;
      const sender = this.devices.find((device) => device.deviceId === body.deviceId)!;
      this.messages.push({ seq, epoch: body.epoch, kind: 'APPLICATION', senderId: sender.userId,
        senderDeviceId: body.deviceId, body: body.body, createdAt: new Date(seq * 1000).toISOString() });
      return { seq, epoch: this.epoch, createdAt: new Date(seq * 1000).toISOString() };
    },
    messages: async (_id: number, after: number) => {
      if (!this.devices.length) throw new ApiError('gone', { status: 404 });
      return this.messages.filter((message) => message.seq > after).slice(0, 100);
    },
    welcomes: async (deviceId: number) => this.welcomes.filter((welcome) => welcome.deviceId === deviceId),
    dropWelcome: async (deviceId: number, welcomeId: number, rejected: boolean) => {
      this.welcomes = this.welcomes.filter((welcome) => welcome.id !== welcomeId);
      if (rejected) {
        this.holders.delete(deviceId);
        this.restartIfOrphaned();
      }
      return true as const;
    },
    keyLog: async (userId: number, after: number) => (this.keyLogs[userId] ?? []).filter((entry) => entry.id > after),
    logHead: async () => {
      if (this.logDown) throw new Error('offline');
      return this.logHead;
    },
    logKeys: async () => this.logKeys,
    logConsistency: async (from: number, to: number) =>
      ({ from, to, proof: from === keyLogVectors.consistency.from && to === keyLogVectors.consistency.to ? keyLogVectors.consistency.proof : [] }),
  };
}

let mockServer: FakeServer;

jest.mock('../../services/messagesApi', () => ({
  messagesApi: new Proxy({}, { get: (_target, name: string) => (...args: unknown[]) =>
    (mockServer.api as unknown as Record<string, (...rest: unknown[]) => unknown>)[name](...args) }),
}));

let nextDeviceId = 1;

async function addDevice(userId: number, suites = [CLASSIC_SUITE, HYBRID_SUITE]): Promise<FakeDevice> {
  const store = memoryKeyStore();
  const vault = createDeviceVault(store);
  const { publicKey } = await vault.createIdentity();
  const prepared = await vault.prepareDevice(userId, 4);
  const deviceId = nextDeviceId++;
  const local = await vault.commitDevice(deviceId, 1);
  const uploads = [...prepared.keyPackages, ...await vault.prepareKeyPackages(2, HYBRID_SUITE)];
  const engine = createMessagingEngine(store, memoryArchive(), serial);
  const client = { ...vault, ...engine } as unknown as WorkerClient;
  const device: FakeDevice = {
    userId,
    deviceId,
    identityKey: toBase64(publicKey),
    messenger: createMessenger(client, userId, async () => local as LocalDevice),
    entry: {
      id: deviceId, signatureKey: toBase64(prepared.signatureKey), credential: toBase64(prepared.credential),
      identitySignature: toBase64(prepared.identitySignature), revoked: false,
      suites,
    },
    packages: uploads.filter((upload) => !upload.lastResort)
      .map((upload) => ({ suite: upload.suite, data: toBase64(upload.data) })),
  };
  mockServer.devices.push(device);
  if (!mockServer.memberIds.includes(userId)) mockServer.memberIds.push(userId);
  return device;
}

const texts = async (device: FakeDevice) =>
  (await device.messenger.history(7, Infinity, 100)).filter((item) => item.kind === 'text').map((item) => item.text);

describe('the messenger', () => {
  beforeEach(() => {
    mockServer = new FakeServer();
  });

  test('founds the group on first sync, the other device joins from its welcome, and messages travel both ways', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);

    expect((await ania.messenger.sync(mockServer.conversation())).outcome).toBe('synced');
    expect(mockServer.epoch).toBe(1);
    expect(await bartek.messenger.acceptWelcomes()).toEqual([7]);
    expect(mockServer.welcomes).toEqual([]);

    await ania.messenger.send(mockServer.conversation(), textPayload('hello', null));
    const atBartek = await bartek.messenger.sync(mockServer.conversation());
    expect(atBartek.items.map((item) => item.text)).toEqual(['hello']);
    expect(atBartek.cursor).toBe(mockServer.messages.length);

    const [hello] = atBartek.items;
    await bartek.messenger.send(mockServer.conversation(), textPayload('hi back', hello.id));
    await ania.messenger.sync(mockServer.conversation());
    expect(await texts(ania)).toEqual(['hello', 'hi back']);
    expect((await ania.messenger.history(7, Infinity, 10))[1].replyTo).toBe(hello.id);
  });

  test('text carries a thread, mentions, files and a time to live only when they are given, and search reads the archive', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    await bartek.messenger.acceptWelcomes();
    const file = { blobId: 1, key: 'a2V5', name: 'Budget.xlsx', type: 'application/vnd.ms-excel', size: 10 };

    expect(Object.keys(textPayload('plain', null))).toEqual(['t', 'id', 'text']);
    const rich = textPayload('look', 'r1', { thread: 't1', mentions: [2], ttl: 60, files: [file] });
    expect(rich).toMatchObject({ replyTo: 'r1', thread: 't1', mentions: [2], ttl: 60, files: [file] });

    await ania.messenger.send(mockServer.conversation(), textPayload('look', null, { thread: 't1', mentions: [2], files: [file] }));
    await bartek.messenger.sync(mockServer.conversation());

    expect((await bartek.messenger.search('LOOK', [7], 5)).map((item) => item.text)).toEqual(['look']);
    expect(await bartek.messenger.search('nothing like it', [7], 5)).toEqual([]);
  });

  async function classicPair() {
    const ania = await addDevice(1, [CLASSIC_SUITE]);
    const bartek = await addDevice(2, [CLASSIC_SUITE]);
    await ania.messenger.rename(mockServer.conversation(), 'Launch');
    await bartek.messenger.acceptWelcomes();
    await bartek.messenger.sync(mockServer.conversation());
    expect(mockServer.suite).toBe(CLASSIC_SUITE);
    return { ania, bartek };
  }

  describe('choosing the suite', () => {
    test('a new conversation is hybrid when every device can join it', async () => {
      const ania = await addDevice(1);
      await addDevice(2);
      await ania.messenger.sync(mockServer.conversation());

      expect(mockServer.suite).toBe(HYBRID_SUITE);
      expect(mockServer.welcomes).toHaveLength(1);
    });

    test('one device that cannot join keeps a new conversation classic, and everyone in it', async () => {
      const ania = await addDevice(1);
      await addDevice(2, [CLASSIC_SUITE]);
      await addDevice(3);
      await ania.messenger.sync(mockServer.conversation());

      expect(mockServer.suite).toBe(CLASSIC_SUITE);
      expect(mockServer.welcomes).toHaveLength(2);
    });

    test('the first message sent once every device is ready moves the conversation, and nobody loses anything', async () => {
      const { ania, bartek } = await classicPair();
      await bartek.messenger.send(mockServer.conversation(), textPayload('before', null));
      expect(mockServer.suite).toBe(CLASSIC_SUITE);

      mockServer.everyoneIsReady();
      ania.messenger.forgetDirectory();
      await ania.messenger.send(mockServer.conversation(), textPayload('after', null));
      expect(mockServer.suite).toBe(HYBRID_SUITE);
      expect(mockServer.epoch).toBe(1);

      await bartek.messenger.sync(mockServer.conversation());
      await bartek.messenger.send(mockServer.conversation(), textPayload('reply', null));
      await ania.messenger.sync(mockServer.conversation());
      for (const device of [ania, bartek]) {
        const kept = await device.messenger.history(7, Infinity, 100);
        expect(kept.map((item) => item.text)).toEqual(['before', 'after', 'reply']);
        expect(await device.messenger.groupNames([7])).toEqual({ 7: 'Launch' });
      }
    });

    test('a new device is added with its history before the conversation moves', async () => {
      const { ania, bartek } = await classicPair();
      await ania.messenger.send(mockServer.conversation(), textPayload('from before', null));
      const phone = await addDevice(2);
      mockServer.joinedAt[2] = '1970-01-01T00:00:00Z';
      bartek.entry.revoked = true;
      mockServer.everyoneIsReady();
      ania.messenger.forgetDirectory();

      await ania.messenger.send(mockServer.conversation(), textPayload('hello phone', null));
      expect(mockServer.suite).toBe(CLASSIC_SUITE);
      await ania.messenger.send(mockServer.conversation(), textPayload('on we go', null));
      expect(mockServer.suite).toBe(HYBRID_SUITE);

      await phone.messenger.acceptWelcomes();
      await phone.messenger.sync(mockServer.conversation());
      expect(await texts(phone)).toEqual(['from before', 'hello phone', 'on we go']);
    });

    test('two people who send at once move it once, and both messages arrive', async () => {
      const { ania, bartek } = await classicPair();
      mockServer.everyoneIsReady();
      [ania, bartek].forEach((device) => device.messenger.forgetDirectory());

      await Promise.all([
        ania.messenger.send(mockServer.conversation(), textPayload('from ania', null)),
        bartek.messenger.send(mockServer.conversation(), textPayload('from bartek', null)),
      ]);

      expect(mockServer.suite).toBe(HYBRID_SUITE);
      for (const device of [ania, bartek]) {
        await device.messenger.sync(mockServer.conversation());
        expect((await texts(device)).sort()).toEqual(['from ania', 'from bartek']);
      }
    });

    test('a refused move does not hold the message back, and is tried again only when the devices change', async () => {
      const { ania } = await classicPair();
      mockServer.everyoneIsReady();
      ania.messenger.forgetDirectory();
      const claim = jest.spyOn(mockServer.api, 'claim');
      const accept = mockServer.api.commit;
      mockServer.api.commit = async () => {
        throw new ApiError('too large', { status: 400 });
      };
      const warn = jest.spyOn(console, 'warn').mockImplementation(() => undefined);

      await ania.messenger.send(mockServer.conversation(), textPayload('one', null));
      await ania.messenger.send(mockServer.conversation(), textPayload('two', null));
      expect(mockServer.suite).toBe(CLASSIC_SUITE);
      expect(claim).toHaveBeenCalledTimes(1);
      expect(warn).toHaveBeenCalledTimes(1);
      warn.mockRestore();

      mockServer.api.commit = accept;
      ania.messenger.forgetDirectory(7);
      await ania.messenger.send(mockServer.conversation(), textPayload('three', null));
      expect(mockServer.suite).toBe(HYBRID_SUITE);
      expect(await texts(ania)).toEqual(['one', 'two', 'three']);
    });
  });

  describe('a conversation the server moved to the hybrid suite', () => {

    test('reads the rest of the old group, founds the new one under the same name and goes on', async () => {
      const { ania, bartek } = await classicPair();
      await bartek.messenger.send(mockServer.conversation(), textPayload('last in the old group', null));
      mockServer.startOver(HYBRID_SUITE);

      const synced = await ania.messenger.sync(mockServer.conversation());
      expect(synced.outcome).toBe('synced');
      expect(synced.items.filter((item) => item.kind === 'text').map((item) => item.text)).toEqual(['last in the old group']);
      expect(mockServer.epoch).toBe(1);
      expect(mockServer.welcomes.map((welcome) => welcome.deviceId)).toEqual([bartek.deviceId]);

      await ania.messenger.send(mockServer.conversation(), textPayload('first in the new group', null));
      await bartek.messenger.sync(mockServer.conversation());
      await bartek.messenger.send(mockServer.conversation(), textPayload('here too', null));
      await ania.messenger.sync(mockServer.conversation());

      for (const device of [ania, bartek]) {
        expect(await texts(device)).toEqual(['last in the old group', 'first in the new group', 'here too']);
        expect(await device.messenger.groupNames([7])).toEqual({ 7: 'Launch' });
      }
    });

    test('a member that never synced in between reads the old messages before it takes the invitation', async () => {
      const { ania, bartek } = await classicPair();
      await ania.messenger.send(mockServer.conversation(), textPayload('unread', null));
      mockServer.startOver(HYBRID_SUITE);
      await ania.messenger.sync(mockServer.conversation());

      expect(await bartek.messenger.acceptWelcomes()).toEqual([7]);
      expect((await bartek.messenger.sync(mockServer.conversation())).items.map((item) => item.text)).toContain('unread');
    });

    test('keeps the invitation while the old messages cannot be read', async () => {
      const { ania, bartek } = await classicPair();
      mockServer.startOver(HYBRID_SUITE);
      await ania.messenger.sync(mockServer.conversation());
      const read = mockServer.api.messages;
      mockServer.api.messages = async () => {
        throw new Error('offline');
      };

      expect(await bartek.messenger.acceptWelcomes()).toEqual([]);
      expect(mockServer.welcomes).toHaveLength(1);
      mockServer.api.messages = read;
      expect(await bartek.messenger.acceptWelcomes()).toEqual([7]);
    });

    test('a message prepared for the old group is sent in the new one', async () => {
      const { ania, bartek } = await classicPair();
      const before = mockServer.conversation();
      mockServer.startOver(HYBRID_SUITE);

      await ania.messenger.send(before, textPayload('caught in between', null));

      await bartek.messenger.sync(mockServer.conversation());
      expect(mockServer.epoch).toBe(1);
      expect(await texts(bartek)).toEqual(['caught in between']);
    });

    test('a member waits while the new group is there but its invitation is not', async () => {
      const { ania, bartek } = await classicPair();
      mockServer.startOver(HYBRID_SUITE);
      bartek.packages = [];
      await ania.messenger.sync(mockServer.conversation());

      expect((await bartek.messenger.sync(mockServer.conversation())).outcome).toBe('waiting');
    });

    test('an invitation that cannot be used is reported, even after reading past it in the old group', async () => {
      const { ania, bartek } = await classicPair();
      mockServer.startOver(HYBRID_SUITE);
      await ania.messenger.sync(mockServer.conversation());
      mockServer.welcomes[0].body = toBase64(new Uint8Array([1, 2, 3]));

      expect(await bartek.messenger.acceptWelcomes()).toEqual([]);
      expect(mockServer.holders.has(bartek.deviceId)).toBe(false);
    });

    test('a suite this client does not know is left alone', async () => {
      const { ania } = await classicPair();
      mockServer.startOver(32);

      expect((await ania.messenger.sync(mockServer.conversation())).outcome).toBe('waiting');
      expect(mockServer.epoch).toBe(0);
    });
  });

  test('a server that does not name a suite gets the classic one', async () => {
    mockServer.suite = undefined;
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.send(mockServer.conversation(), textPayload('hello', null));
    await bartek.messenger.acceptWelcomes();
    await bartek.messenger.sync(mockServer.conversation());

    expect(await texts(bartek)).toEqual(['hello']);
  });

  test('a device without a welcome in a group that already has commits waits', async () => {
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());
    const late = await addDevice(2);

    expect(await late.messenger.sync(mockServer.conversation())).toEqual({ outcome: 'waiting', items: [], cursor: 0 });
  });

  test('sending into a group that changed adds the newcomer first and shares the history the setting allows', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    await bartek.messenger.acceptWelcomes();
    await ania.messenger.send(mockServer.conversation(), textPayload('before celina', null));

    mockServer.historyVisibility = 'ALL';
    const celina = await addDevice(3);
    mockServer.needsCommit = true;
    ania.messenger.forgetDirectory(7);
    await ania.messenger.send(mockServer.conversation(), textPayload('welcome celina', null));

    expect(await celina.messenger.acceptWelcomes()).toEqual([7]);
    await celina.messenger.sync(mockServer.conversation());
    expect(await texts(celina)).toEqual(['before celina', 'welcome celina']);
    await bartek.messenger.sync(mockServer.conversation());
    expect(await texts(bartek)).toEqual(['before celina', 'welcome celina']);
  });

  describe.each([
    ['a device of an account whose key never changed', false, ['before the new device', 'welcome back']],
    ['a device under a replaced identity', true, ['welcome back']],
  ])('a newcomer that is %s', (_name, replaced, expected) => {
    test('gets only the history that fits', async () => {
      const ania = await addDevice(1);
      const bartek = await addDevice(2);
      await ania.messenger.sync(mockServer.conversation());
      await bartek.messenger.acceptWelcomes();
      mockServer.joinedAt[2] = '1970-01-01T00:00:00Z';
      await ania.messenger.send(mockServer.conversation(), textPayload('before the new device', null));

      mockServer.devices = mockServer.devices.filter((device) => device !== bartek);
      if (replaced) {
        mockServer.keyLogs[2] = [{ id: 1, change: 'IDENTITY', subject: '', prevHash: null, entryHash: '',
          at: '2026-11-19T11:00:00Z' }];
      }
      const fresh = await addDevice(2);
      mockServer.needsCommit = true;
      ania.messenger.forgetDirectory(7);
      await ania.messenger.send(mockServer.conversation(), textPayload('welcome back', null));

      expect(await fresh.messenger.acceptWelcomes()).toEqual([7]);
      await fresh.messenger.sync(mockServer.conversation());
      expect(await texts(fresh)).toEqual(expected);
    });
  });

  test('a welcome from a member who then started over restarts the group instead of leaving it waiting forever', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    await bartek.messenger.acceptWelcomes();

    const aniaAgain = await addDevice(1);
    mockServer.replaceDevice(ania);
    bartek.messenger.forgetDirectory();
    await bartek.messenger.settle(mockServer.conversation());
    const bartekAgain = await addDevice(2);
    mockServer.replaceDevice(bartek);

    expect(await aniaAgain.messenger.acceptWelcomes()).toEqual([]);
    aniaAgain.messenger.forgetDirectory();

    expect((await aniaAgain.messenger.sync(mockServer.conversation())).outcome).toBe('synced');
    expect(await bartekAgain.messenger.acceptWelcomes()).toEqual([7]);
  });

  test('a welcome is kept while the directory cannot be read, and reading it twice at once rejects nothing', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    const dropped = jest.spyOn(mockServer.api, 'dropWelcome');
    const read = mockServer.api.directory;

    mockServer.api.directory = async () => {
      throw new Error('offline');
    };
    expect(await bartek.messenger.acceptWelcomes()).toEqual([]);
    expect(dropped).not.toHaveBeenCalled();

    mockServer.api.directory = read;
    await Promise.all([bartek.messenger.acceptWelcomes(), bartek.messenger.acceptWelcomes()]);
    expect(dropped.mock.calls.map((call) => call[2])).toEqual([false]);
    expect((await bartek.messenger.sync(mockServer.conversation())).outcome).toBe('synced');
  });

  test('messages pulled by a second look at the invitations, or by a send, are still handed over by the next sync', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    const shown = async (device: FakeDevice) =>
      (await device.messenger.sync(mockServer.conversation())).items.map((item) => item.text);
    await ania.messenger.send(mockServer.conversation(), textPayload('hello', null));

    const [, synced] = await Promise.all([bartek.messenger.acceptWelcomes(), shown(bartek), bartek.messenger.acceptWelcomes()]);
    expect(synced).toEqual(['hello']);

    await ania.messenger.send(mockServer.conversation(), textPayload('while bartek types', null));
    await bartek.messenger.send(mockServer.conversation(), textPayload('hi', null));
    expect(await shown(bartek)).toEqual(['while bartek types']);
  });

  test('a welcome to a conversation the account has left is thrown away', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    mockServer.api.directory = async () => {
      throw new ApiError('gone', { status: 404 });
    };

    expect(await bartek.messenger.acceptWelcomes()).toEqual([]);
    expect(mockServer.welcomes).toEqual([]);
  });

  test('settling adds a newcomer without anyone having to send, and a device outside the group leaves it alone', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    await bartek.messenger.acceptWelcomes();

    const celina = await addDevice(3);
    mockServer.needsCommit = true;
    ania.messenger.forgetDirectory();
    expect(await celina.messenger.settle(mockServer.conversation())).toBeNull();

    const settled = await ania.messenger.settle(mockServer.conversation());

    expect(settled?.outcome).toBe('synced');
    expect(mockServer.needsCommit).toBe(false);
    expect(await celina.messenger.acceptWelcomes()).toEqual([7]);
    expect((await celina.messenger.sync(mockServer.conversation())).outcome).toBe('synced');
  });

  test('a device that has not been added yet refuses to send instead of starting the group over', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    await bartek.messenger.acceptWelcomes();
    const celina = await addDevice(3);
    mockServer.needsCommit = true;
    const epoch = mockServer.epoch;
    const stock = ania.packages.length + bartek.packages.length;

    await expect(celina.messenger.send(mockServer.conversation(), textPayload('too early', null)))
      .rejects.toMatchObject({ code: 'NOT_IN_GROUP' });

    expect(mockServer.epoch).toBe(epoch);
    expect(ania.packages.length + bartek.packages.length).toBe(stock);
  });

  test('settling commits nothing when the group already holds every device', async () => {
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());
    const epoch = mockServer.epoch;

    const settled = await ania.messenger.settle(mockServer.conversation());

    expect(settled?.outcome).toBe('synced');
    expect(mockServer.epoch).toBe(epoch);
  });

  test('a newcomer to a joiners-only group sees nothing from before', async () => {
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());
    await ania.messenger.send(mockServer.conversation(), textPayload('private past', null));
    const bartek = await addDevice(2);
    mockServer.needsCommit = true;
    ania.messenger.forgetDirectory();
    await ania.messenger.send(mockServer.conversation(), textPayload('from now on', null));

    await bartek.messenger.acceptWelcomes();
    await bartek.messenger.sync(mockServer.conversation());

    expect(await texts(bartek)).toEqual(['from now on']);
  });

  test('a refused send catches up and tries again, and keeps refusing only so long', async () => {
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());

    mockServer.refuseNextPost = true;
    await ania.messenger.send(mockServer.conversation(), textPayload('second try', null));
    expect(await texts(ania)).toEqual(['second try']);

    mockServer.api.post = async () => {
      throw mockServer.stale();
    };
    await expect(ania.messenger.send(mockServer.conversation(), textPayload('never', null)))
      .rejects.toMatchObject({ code: 'STALE_EPOCH' });
  });

  test('a rename founds a new group with its name, and a later rename travels to everyone', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);

    await ania.messenger.rename(mockServer.conversation(), 'Launch');
    await bartek.messenger.acceptWelcomes();
    expect(await bartek.messenger.groupNames([7])).toEqual({ 7: 'Launch' });

    await bartek.messenger.rename(mockServer.conversation(), 'Relaunch');
    await ania.messenger.sync(mockServer.conversation());
    expect(await ania.messenger.groupNames([7])).toEqual({ 7: 'Relaunch' });
  });

  test('both sides see the same security code, a mark sticks, and a new device of a contact is noticed', async () => {
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());

    const seenByAnia = await ania.messenger.verification(7, 2);
    const seenByBartek = await bartek.messenger.verification(7, 1);
    expect(seenByAnia?.digits).toHaveLength(60);
    expect(seenByAnia?.digits).toBe(seenByBartek?.digits);
    await ania.messenger.setVerified(2, seenByAnia!.identityKey, true);
    expect((await ania.messenger.verification(7, 2))?.verified).toBe(true);
    expect(await ania.messenger.verification(7, 99)).toBeNull();

    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
    const { entryHash } = await import('../../crypto/keyLog');
    const subject = new Uint8Array(32).fill(5);
    mockServer.keyLogs[2] = [{ id: 1, change: 'DEVICE_ADDED', subject: toBase64(subject), prevHash: null,
      entryHash: toBase64(await entryHash(null, 'DEVICE_ADDED', subject)), at: '2026-11-19T10:00:00Z' }];
    const notices = await ania.messenger.checkTrust(mockServer.conversation());
    expect(notices.map((notice) => notice.notice)).toEqual([{ code: 'device-added', userId: 2 }]);
  });

  test('warns once when the signed log head does not verify, and says nothing while it cannot be fetched', async () => {
    const vectors = keyLogVectors;
    const good: SignedHead = { ...vectors.heads[1], signedAt: new Date(vectors.heads[1].signedAt).toISOString() };
    mockServer.logKeys = [{ keyId: vectors.keyId, publicKey: vectors.publicKey,
      publicKeyMlDsa: vectors.publicKeyMlDsa, addedAt: '' }];
    const ania = await addDevice(1);
    await addDevice(2);
    mockServer.memberIds = [1, 2];
    await ania.messenger.sync(mockServer.conversation());

    mockServer.logHead = good;
    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
    mockServer.logDown = true;
    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
    mockServer.logDown = false;
    mockServer.logHead = { ...good, rootHash: good.rootHash.replace(/^./, 'A') };
    const notices = await ania.messenger.checkTrust(mockServer.conversation());
    expect(notices.map((notice) => notice.notice)).toEqual([{ code: 'log-forked', userId: null }]);
    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
  });

  test('a head another member sent along is checked against the next head with a consistency proof', async () => {
    const signed = (index: number): SignedHead =>
      ({ ...keyLogVectors.heads[index], signedAt: new Date(keyLogVectors.heads[index].signedAt).toISOString() });
    mockServer.logKeys = [{ keyId: keyLogVectors.keyId, publicKey: keyLogVectors.publicKey,
      publicKeyMlDsa: keyLogVectors.publicKeyMlDsa, addedAt: '' }];
    const ania = await addDevice(1);
    const bartek = await addDevice(2);
    await ania.messenger.sync(mockServer.conversation());
    await bartek.messenger.acceptWelcomes();

    mockServer.logHead = signed(0);
    await bartek.messenger.checkTrust(mockServer.conversation());
    await bartek.messenger.send(mockServer.conversation(), textPayload('with a head', null));
    await ania.messenger.sync(mockServer.conversation());

    mockServer.logHead = signed(1);
    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
  });

  test('tells a person about keys and devices added to their own account that this device did not add', async () => {
    const { entryHash } = await import('../../crypto/keyLog');
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());
    const chain: KeyLogEntry[] = [];
    const add = async (change: KeyLogEntry['change'], subject: Uint8Array) => {
      const prev = chain.length ? chain[chain.length - 1].entryHash : null;
      const hash = toBase64(await entryHash(prev ? fromBase64(prev) : null, change, subject));
      chain.push({ id: chain.length + 1, change, subject: toBase64(subject), prevHash: prev, entryHash: hash, at: '2026-12-09T10:00:00Z' });
    };

    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
    await add('IDENTITY', fromBase64(ania.identityKey));
    await add('DEVICE_ADDED', fromBase64(ania.entry.signatureKey));
    mockServer.keyLogs[1] = [...chain];
    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);

    await add('IDENTITY', new Uint8Array(32).fill(7));
    await add('DEVICE_ADDED', new Uint8Array(32).fill(8));
    mockServer.keyLogs[1] = [...chain];
    const notices = await ania.messenger.checkTrust(mockServer.conversation());
    expect(notices.map((notice) => notice.notice)).toEqual([
      { code: 'own-key-added', userId: 1 }, { code: 'own-device-added', userId: 1 }]);

    mockServer.keyLogs[1] = [{ ...chain[3], id: 5, prevHash: toBase64(new Uint8Array(32).fill(1)) }];
    expect((await ania.messenger.checkTrust(mockServer.conversation())).map((notice) => notice.notice?.code)).toEqual(['log-rewritten']);
  });

  test('refuses to send once the log fails verification, until the person sends anyway', async () => {
    const signed = (index: number): SignedHead =>
      ({ ...keyLogVectors.heads[index], signedAt: new Date(keyLogVectors.heads[index].signedAt).toISOString() });
    mockServer.logKeys = [{ keyId: keyLogVectors.keyId, publicKey: keyLogVectors.publicKey,
      publicKeyMlDsa: keyLogVectors.publicKeyMlDsa, addedAt: '' }];
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());

    mockServer.logHead = signed(0);
    await ania.messenger.checkTrust(mockServer.conversation());
    expect(await ania.messenger.trustPaused()).toBe(false);
    mockServer.logHead = { ...signed(1), rootHash: signed(1).rootHash.replace(/^./, 'A') };
    await ania.messenger.checkTrust(mockServer.conversation());

    expect(await ania.messenger.trustPaused()).toBe(true);
    await expect(ania.messenger.send(mockServer.conversation(), textPayload('hello', null)))
      .rejects.toMatchObject({ code: 'LOG_UNVERIFIED' });
    await ania.messenger.resumeSending();
    await ania.messenger.send(mockServer.conversation(), textPayload('hello', null));
    expect(await texts(ania)).toEqual(['hello']);
  });

  test('an own key log that cannot be read is skipped without a notice', async () => {
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());
    const read = mockServer.api.keyLog;
    mockServer.api.keyLog = async (userId: number, after: number) => {
      if (userId === 1) throw new Error('offline');
      return read(userId, after);
    };

    expect(await ania.messenger.checkTrust(mockServer.conversation())).toEqual([]);
  });

  test('a fetch that fails never pauses sending', async () => {
    const ania = await addDevice(1);
    await ania.messenger.sync(mockServer.conversation());
    mockServer.logDown = true;

    await ania.messenger.checkTrust(mockServer.conversation());

    expect(await ania.messenger.trustPaused()).toBe(false);
  });

  test('a device that is not this account\'s is not used, and a missing conversation reads as gone', async () => {
    const ania = await addDevice(1);
    const stranger = createMessenger({} as WorkerClient, 2, async () => ({ userId: 1, deviceId: ania.deviceId,
      signatureKey: new Uint8Array(), boundSessionId: 1 }));

    expect(await stranger.device()).toBeNull();
    expect(await stranger.acceptWelcomes()).toEqual([]);
    expect(await stranger.groupNames([7])).toEqual({});
    expect(await stranger.checkTrust(mockServer.conversation())).toEqual([]);
    await expect(stranger.sync(mockServer.conversation())).rejects.toThrow('no messaging device');
    expect(isGone(new ApiError('gone', { status: 404 }))).toBe(true);
    expect(isGone(new Error('other'))).toBe(false);
  });

  test('without a device reader it asks this browser, which has none to find in a test', async () => {
    expect(await createMessenger({} as WorkerClient, 1).device()).toBeNull();
  });
});
