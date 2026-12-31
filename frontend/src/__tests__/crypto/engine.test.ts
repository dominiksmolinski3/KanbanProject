/**
 * @jest-environment node
 */
import { keyLogVectors as vectors } from '../../testFixtures/keyLogVectors';
import type { LogEvidence } from '../../crypto/engine';
import type { LogKey, SignedHead } from '../../crypto/logProof';
import { memoryArchive } from '../../crypto/archive';
import { CLASSIC_SUITE, HYBRID_SUITE } from '../../crypto/constants';
import { concat, fromBase64, toBase64 } from '../../crypto/bytes';
import { createDeviceVault } from '../../crypto/deviceVault';
import {
  createMessagingEngine,
  type DirectoryMember,
  type Lock,
  type MessagingEngine,
  type ServerMessage,
} from '../../crypto/engine';
import { entryHash, type KeyLogEntry } from '../../crypto/keyLog';
import { memoryKeyStore } from '../../crypto/keyStore';
import type { Payload } from '../../crypto/payload';

const serial: Lock = (work) => work();

interface Device {
  userId: number;
  deviceId: number;
  engine: MessagingEngine;
  directoryEntry: DirectoryMember['devices'][number];
  identityKey: string;
  binding: Pick<DirectoryMember, 'identityKeyMlDsa' | 'bindingSignature' | 'bindingSignatureMlDsa'>;
  packages: string[];
  hybridPackages: string[];
  recovery: { key: string; wrappedPrivate: Uint8Array; publicKey: Uint8Array };
}

let nextDeviceId = 1;
const RECOVERY_KEY = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789ABCDEFGHJKLMNPQR';

async function newDevice(userId: number, sameAccountAs?: Device): Promise<Device> {
  const store = memoryKeyStore();
  const vault = createDeviceVault(store);
  let recovery: Device['recovery'];
  let binding: Device['binding'];
  if (sameAccountAs) {
    ({ recovery, binding } = sameAccountAs);
    await vault.restoreWithRecoveryKey(recovery.key,
      { publicKey: recovery.publicKey, wrappedPrivate: recovery.wrappedPrivate });
  } else {
    const identity = await vault.createIdentity();
    recovery = { key: RECOVERY_KEY, publicKey: identity.publicKey,
      wrappedPrivate: (await vault.wrapForRecovery(RECOVERY_KEY)).wrappedPrivate };
    binding = {
      identityKeyMlDsa: toBase64(identity.publicKeyMlDsa),
      bindingSignature: toBase64(identity.bindingSignature),
      bindingSignatureMlDsa: toBase64(identity.bindingSignatureMlDsa),
    };
  }
  const prepared = await vault.prepareDevice(userId, 5);
  const deviceId = nextDeviceId++;
  await vault.commitDevice(deviceId, 1);
  const hybrid = await vault.prepareKeyPackages(2, HYBRID_SUITE);
  return {
    userId,
    deviceId,
    identityKey: toBase64(recovery.publicKey),
    binding,
    recovery,
    engine: createMessagingEngine(store, memoryArchive(), serial),
    directoryEntry: {
      id: deviceId,
      signatureKey: toBase64(prepared.signatureKey),
      credential: toBase64(prepared.credential),
      identitySignature: toBase64(prepared.identitySignature),
      identitySignatureMlDsa: toBase64(prepared.identitySignatureMlDsa),
      revoked: false,
    },
    packages: prepared.keyPackages.filter((upload) => !upload.lastResort).map((upload) => toBase64(upload.data)),
    hybridPackages: hybrid.map((upload) => toBase64(upload.data)),
  };
}

class FakeServer {
  epoch = 0;
  messages: ServerMessage[] = [];
  welcomes = new Map<number, { seq: number; body: string }>();
  members: Device[][] = [];

  directory(): DirectoryMember[] {
    return this.members.map((devices) => ({
      userId: devices[0].userId,
      identityKey: devices[0].identityKey,
      ...devices[0].binding,
      devices: devices.map((device) => device.directoryEntry),
    }));
  }

  claim(deviceIds: number[]) {
    return this.members.flat()
      .filter((device) => deviceIds.includes(device.deviceId) && device.packages.length)
      .map((device) => ({ deviceId: device.deviceId, keyPackage: device.packages.shift()! }));
  }

  commit(sender: Device, epoch: number, commit: string, welcome: string | null, welcomeDeviceIds: number[]) {
    if (epoch !== this.epoch) return null;
    this.epoch++;
    const seq = this.messages.length + 1;
    this.messages.push({ seq, epoch, kind: 'COMMIT', senderId: sender.userId, senderDeviceId: sender.deviceId,
      body: commit, createdAt: new Date(seq * 1000).toISOString() });
    welcomeDeviceIds.forEach((id) => this.welcomes.set(id, { seq, body: welcome! }));
    return seq;
  }

  post(sender: Device, epoch: number, body: string) {
    if (epoch !== this.epoch) return null;
    const seq = this.messages.length + 1;
    this.messages.push({ seq, epoch, kind: 'APPLICATION', senderId: sender.userId, senderDeviceId: sender.deviceId,
      body, createdAt: new Date(seq * 1000).toISOString() });
    return seq;
  }
}

const CONVERSATION = 7;
const GROUP_ID = toBase64(new TextEncoder().encode('conversation-7'));

async function reconcile(server: FakeServer, device: Device, name?: string) {
  const status = await device.engine.groupStatus(CONVERSATION);
  const directory = server.directory();
  const wanted = status.hasGroup
    ? (await device.engine.planChanges(CONVERSATION, directory)).addDeviceIds
    : await device.engine.liveDeviceIds(directory);
  const prepared = await device.engine.prepareCommit(CONVERSATION, directory, {
    groupId: status.hasGroup ? undefined : GROUP_ID,
    keyPackages: server.claim(wanted),
    name,
  });
  const seq = server.commit(device, prepared.epoch, prepared.commit, prepared.welcome, prepared.welcomeDeviceIds);
  if (seq === null) {
    await device.engine.discardCommit(CONVERSATION);
    return null;
  }
  await device.engine.confirmCommit(CONVERSATION, seq, new Date().toISOString());
  return { seq, welcomed: prepared.welcomeDeviceIds };
}

async function join(server: FakeServer, device: Device) {
  const welcome = server.welcomes.get(device.deviceId)!;
  await device.engine.acceptWelcome(CONVERSATION, welcome.seq, welcome.body, server.directory());
}

async function send(server: FakeServer, device: Device, payload: Payload) {
  const encrypted = await device.engine.encryptPayload(CONVERSATION, payload);
  const seq = server.post(device, encrypted.epoch, encrypted.body);
  if (seq === null) return null;
  await device.engine.recordSent(CONVERSATION, seq, payload, device.userId, new Date().toISOString());
  return seq;
}

const sync = (server: FakeServer, device: Device) =>
  device.engine.receiveMessages(CONVERSATION, server.messages, server.directory(), device.deviceId);

const texts = async (device: Device) =>
  (await device.engine.readArchive(CONVERSATION, Infinity, 100)).filter((m) => m.kind === 'text').map((m) => m.text);

describe('the messaging engine', () => {
  test('two people talk, react, edit and delete, and nobody can edit somebody else\'s message', async () => {
    const server = new FakeServer();
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    server.members = [[alice], [bob]];

    const founded = await reconcile(server, alice);
    expect(founded?.welcomed).toEqual([bob.deviceId]);
    await join(server, bob);

    await send(server, alice, { t: 'text', id: 'm1', text: 'hello Bob' });
    const atBob = await sync(server, bob);
    expect(atBob.items.map((item) => [item.senderId, item.text])).toEqual([[1, 'hello Bob']]);

    await send(server, bob, { t: 'react', id: 'r1', target: 'm1', emoji: '👍', on: true });
    await send(server, bob, { t: 'edit', id: 'e1', target: 'm1', text: 'forged' });
    await send(server, alice, { t: 'edit', id: 'e2', target: 'm1', text: 'hello, Bob' });
    await sync(server, alice);
    await sync(server, bob);

    for (const device of [alice, bob]) {
      const [message] = await device.engine.readArchive(CONVERSATION, Infinity, 10);
      expect(message.text).toBe('hello, Bob');
      expect(message.editedAt).not.toBeNull();
      expect(message.reactions).toEqual({ '👍': [2] });
    }

    await send(server, alice, { t: 'delete', id: 'd1', target: 'm1' });
    await sync(server, bob);
    const [deleted] = await bob.engine.readArchive(CONVERSATION, Infinity, 10);
    expect(deleted).toMatchObject({ deleted: true, text: '', reactions: {} });
  });

  describe('when a hybrid group replaces the classic one', () => {
    const NEXT_GROUP = toBase64(new TextEncoder().encode('conversation-7, hybrid'));

    async function classicPair() {
      const server = new FakeServer();
      const alice = await newDevice(1);
      const bob = await newDevice(2);
      server.members = [[alice], [bob]];
      await reconcile(server, alice, 'Launch');
      await join(server, bob);
      return { server, alice, bob };
    }

    async function foundHybrid(server: FakeServer, founder: Device, other: Device) {
      const prepared = await founder.engine.prepareCommit(CONVERSATION, server.directory(), {
        groupId: NEXT_GROUP, suite: HYBRID_SUITE,
        keyPackages: [{ deviceId: other.deviceId, keyPackage: other.hybridPackages.shift()! }],
      });
      server.epoch = 0;
      const seq = server.commit(founder, prepared.epoch, prepared.commit, prepared.welcome, prepared.welcomeDeviceIds)!;
      return { prepared, seq };
    }

    test('it keeps the name and the archive, and what the old group sent last is still read', async () => {
      const { server, alice, bob } = await classicPair();
      await send(server, bob, { t: 'text', id: 'old', text: 'in the old group' });
      await sync(server, alice);
      const { prepared, seq } = await foundHybrid(server, alice, bob);
      expect(prepared).toMatchObject({ epoch: 0, suite: HYBRID_SUITE, welcomeDeviceIds: [bob.deviceId] });
      await alice.engine.confirmCommit(CONVERSATION, seq, new Date().toISOString());
      await join(server, bob);

      for (const device of [alice, bob]) {
        expect(await device.engine.groupStatus(CONVERSATION)).toMatchObject({ suite: HYBRID_SUITE, epoch: 1, name: 'Launch' });
      }
      await send(server, bob, { t: 'text', id: 'new', text: 'in the new group' });
      await sync(server, alice);
      expect(await texts(alice)).toEqual(['in the old group', 'in the new group']);
      expect(await texts(bob)).toEqual(['in the old group', 'in the new group']);
    });

    test('a member still in the old group passes over the new one, and a founder that lost the answer adopts its own', async () => {
      const { server, alice, bob } = await classicPair();
      await foundHybrid(server, alice, bob);

      expect((await sync(server, bob)).items.filter((item) => item.kind !== 'notice')).toEqual([]);
      expect(await bob.engine.groupStatus(CONVERSATION)).toMatchObject({ suite: CLASSIC_SUITE, cursor: server.messages.length });
      await sync(server, alice);
      expect(await alice.engine.groupStatus(CONVERSATION)).toMatchObject({ suite: HYBRID_SUITE, epoch: 1 });
    });

    test('a welcome to a classic group no longer replaces it', async () => {
      const { server, alice, bob } = await classicPair();
      const { seq } = await foundHybrid(server, alice, bob);
      await alice.engine.confirmCommit(CONVERSATION, seq, new Date().toISOString());
      await join(server, bob);
      const classic = await bob.engine.prepareCommit(CONVERSATION, server.directory(), {
        groupId: GROUP_ID, keyPackages: [{ deviceId: alice.deviceId, keyPackage: alice.packages.shift()! }],
      });

      await expect(alice.engine.acceptWelcome(CONVERSATION, 9, classic.welcome!, server.directory())).rejects.toThrow('WeakerSuite');
      expect((await alice.engine.groupStatus(CONVERSATION)).suite).toBe(HYBRID_SUITE);
    });

    test('only devices with hybrid packages are added, and a classic package is passed over', async () => {
      const { server, alice, bob } = await classicPair();
      expect(await alice.engine.liveDeviceIds(server.directory(), HYBRID_SUITE)).toEqual([]);
      expect(await alice.engine.liveDeviceIds(server.directory())).toEqual([bob.deviceId]);
      bob.directoryEntry.suites = [CLASSIC_SUITE, HYBRID_SUITE];
      expect(await alice.engine.liveDeviceIds(server.directory(), HYBRID_SUITE)).toEqual([bob.deviceId]);

      const prepared = await alice.engine.prepareCommit(CONVERSATION, server.directory(), {
        groupId: NEXT_GROUP, suite: HYBRID_SUITE, keyPackages: [{ deviceId: bob.deviceId, keyPackage: bob.packages.shift()! }],
      });
      expect(prepared).toMatchObject({ welcome: null, welcomeDeviceIds: [] });
    });
  });

  test('a new device of a member is added by someone else, and receives the history of that account', async () => {
    const server = new FakeServer();
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    server.members = [[alice], [bob]];
    await reconcile(server, alice, 'Launch');
    await join(server, bob);
    await send(server, alice, { t: 'text', id: 'm1', text: 'first' });
    await send(server, bob, { t: 'text', id: 'm2', text: 'second' });
    await sync(server, bob);

    const alice2 = await newDevice(1, alice);
    server.members[0] = [alice, alice2];
    const plan = await bob.engine.planChanges(CONVERSATION, server.directory());
    expect(plan).toEqual({ addDeviceIds: [alice2.deviceId], removals: 0 });

    const added = await reconcile(server, bob);
    expect(added?.welcomed).toEqual([alice2.deviceId]);
    await join(server, alice2);
    const credentials = await bob.engine.credentialsOf(server.directory(), added!.welcomed);
    for (const chunk of await bob.engine.historyFor(CONVERSATION, null, credentials)) {
      await send(server, bob, chunk);
    }
    await sync(server, alice2);
    await sync(server, alice);

    expect(await texts(alice2)).toEqual(['first', 'second']);
    expect(await texts(alice)).toEqual(['first', 'second']);
  });

  test('two commits race for one epoch: the loser drops its own and takes the winner\'s', async () => {
    const server = new FakeServer();
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    server.members = [[alice], [bob]];
    await reconcile(server, alice, 'Team');
    await join(server, bob);

    const directory = server.directory();
    const fromAlice = await alice.engine.prepareCommit(CONVERSATION, directory, { keyPackages: [], name: 'Alice wins' });
    const fromBob = await bob.engine.prepareCommit(CONVERSATION, directory, { keyPackages: [], name: 'Bob loses' });
    const seq = server.commit(alice, fromAlice.epoch, fromAlice.commit, null, []);
    expect(server.commit(bob, fromBob.epoch, fromBob.commit, null, [])).toBeNull();
    await bob.engine.discardCommit(CONVERSATION);
    await alice.engine.confirmCommit(CONVERSATION, seq!, new Date().toISOString());
    await sync(server, bob);

    expect((await bob.engine.groupStatus(CONVERSATION)).name).toBe('Alice wins');
    expect((await alice.engine.groupStatus(CONVERSATION)).epoch).toBe(2);
    await send(server, bob, { t: 'text', id: 'after', text: 'still talking' });
    expect((await sync(server, alice)).items.map((item) => item.text)).toEqual(['still talking']);
  });

  test('a message sent between a sync and a commit is read with the old epoch before the commit is adopted', async () => {
    const server = new FakeServer();
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    server.members = [[alice], [bob]];
    await reconcile(server, alice, 'Before');
    await join(server, bob);

    const prepared = await alice.engine.prepareCommit(CONVERSATION, server.directory(), { keyPackages: [], name: 'After' });
    await send(server, bob, { t: 'text', id: 'between', text: 'sent in the gap' });
    server.epoch = prepared.epoch;
    const seq = server.commit(alice, prepared.epoch, prepared.commit, null, []);
    await alice.engine.confirmCommit(CONVERSATION, seq!, new Date().toISOString());
    expect((await alice.engine.groupStatus(CONVERSATION)).name).toBe('Before');

    const received = await sync(server, alice);

    expect(received.items.filter((item) => item.kind === 'text').map((item) => item.text)).toEqual(['sent in the gap']);
    expect((await alice.engine.groupStatus(CONVERSATION)).name).toBe('After');
  });

  test('a removed member is told so, and the archive keeps only what it could read', async () => {
    const server = new FakeServer();
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    const carol = await newDevice(3);
    server.members = [[alice], [bob], [carol]];
    await reconcile(server, alice, 'Three');
    await join(server, bob);
    await join(server, carol);
    await send(server, alice, { t: 'text', id: 'm1', text: 'all three' });

    server.members = [[alice], [bob]];
    const removal = await reconcile(server, alice);
    expect(removal).not.toBeNull();
    await send(server, alice, { t: 'text', id: 'm2', text: 'just us' });

    const atCarol = await sync(server, carol);
    const atBob = await sync(server, bob);

    expect(atCarol.removed).toBe(true);
    expect(await texts(carol)).toEqual(['all three']);
    expect(await texts(bob)).toEqual(['all three', 'just us']);
    expect(atBob.items.filter((item) => item.kind === 'notice').map((item) => item.notice)).toEqual(
      [{ code: 'left', userId: 3 }]);
  });

  test('a device that joins later is sent the history it was not there for', async () => {
    const server = new FakeServer();
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    server.members = [[alice], [bob]];
    await reconcile(server, alice);
    await join(server, bob);
    await send(server, alice, { t: 'text', id: 'm1', text: 'before dave' });
    await send(server, bob, { t: 'text', id: 'm2', text: 'also before' });
    await sync(server, alice);

    const dave = await newDevice(4);
    server.members.push([dave]);
    const added = await reconcile(server, alice);
    expect(added?.welcomed).toEqual([dave.deviceId]);
    await join(server, dave);
    const credentials = await alice.engine.credentialsOf(server.directory(), [dave.deviceId]);
    for (const chunk of await alice.engine.historyFor(CONVERSATION, null, credentials)) {
      await send(server, alice, chunk);
    }

    await sync(server, dave);
    await sync(server, bob);

    expect(await texts(dave)).toEqual(['before dave', 'also before']);
    expect(await texts(bob)).toEqual(['before dave', 'also before']);
  });

  test('a hybrid account counts a device only with both signatures and a binding both keys made', async () => {
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    const bobsPhone = await newDevice(2, bob);
    const carol = await newDevice(3);
    const server = new FakeServer();
    server.members = [[alice], [bob, bobsPhone]];
    const member = (devices: Device[]) => server.directory().find((entry) => entry.userId === devices[0].userId)!;

    expect(await alice.engine.liveDeviceIds(server.directory())).toEqual([bob.deviceId, bobsPhone.deviceId]);

    const unsigned = { ...member([bob]), devices: [bob.directoryEntry, { ...bobsPhone.directoryEntry, identitySignatureMlDsa: null }] };
    expect(await alice.engine.liveDeviceIds([member([alice]), unsigned])).toEqual([bob.deviceId]);

    const swapped = { ...member([bob]), identityKeyMlDsa: carol.binding.identityKeyMlDsa };
    expect(await alice.engine.liveDeviceIds([member([alice]), swapped])).toEqual([]);

    const classical = { userId: 2, identityKey: bob.identityKey, devices: [bob.directoryEntry, bobsPhone.directoryEntry] };
    expect(await carol.engine.liveDeviceIds([classical])).toEqual([bob.deviceId, bobsPhone.deviceId]);
  });

  test('an identity once seen with an ML-DSA key is never trusted without that key', async () => {
    const store = memoryKeyStore();
    const vault = createDeviceVault(store);
    await vault.createIdentity();
    await vault.prepareDevice(1, 1);
    await vault.commitDevice(900, 1);
    const reader = () => createMessagingEngine(store, memoryArchive(), serial);
    const bob = await newDevice(2);
    const rogue = await newDevice(2, bob);
    const hybrid: DirectoryMember = { userId: 2, identityKey: bob.identityKey, ...bob.binding, devices: [bob.directoryEntry] };
    const forged = { ...rogue.directoryEntry, identitySignatureMlDsa: null };
    const stripped: DirectoryMember = { userId: 2, identityKey: bob.identityKey, devices: [bob.directoryEntry, forged] };

    expect(await reader().liveDeviceIds([stripped])).toEqual([bob.deviceId, rogue.deviceId]);
    expect(await reader().liveDeviceIds([hybrid])).toEqual([bob.deviceId]);

    expect(await reader().liveDeviceIds([stripped])).toEqual([]);
    expect(await reader().liveDeviceIds([hybrid])).toEqual([bob.deviceId]);
  });

  test('a contact whose ML-DSA key disappears is reported once and is no longer verified', async () => {
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    const keys = { userId: 2, identityKey: bob.identityKey, log: [] };
    const hybrid = { ...keys, identityKeyMlDsa: bob.binding.identityKeyMlDsa };
    const notices = async (contact: typeof keys) => (await alice.engine.checkContacts([contact]))[0].notices;

    expect(await notices(hybrid)).toEqual([]);
    await alice.engine.setVerified(2, bob.identityKey, true);
    expect(await notices(hybrid)).toEqual([]);
    expect((await alice.engine.pins([2]))[0].verified).toBe(true);

    expect(await notices(keys)).toEqual(['identity-changed']);
    expect((await alice.engine.pins([2]))[0].verified).toBe(false);
    expect(await notices(keys)).toEqual([]);
  });

  test('the own log warns about a key of another identity, not about this one gaining its ML-DSA key', async () => {
    const alice = await newDevice(1);
    const other = await newDevice(1);
    const hybrid = (one: Device, two: Device) =>
      concat(fromBase64(one.identityKey), fromBase64(two.binding.identityKeyMlDsa!));
    let last: KeyLogEntry | null = null;
    const publish = async (subject: Uint8Array) => {
      const prevHash: string | null = last?.entryHash ?? null;
      last = { id: (last?.id ?? 0) + 1, change: 'IDENTITY', subject: toBase64(subject), prevHash, at: '',
        entryHash: toBase64(await entryHash(prevHash ? fromBase64(prevHash) : null, 'IDENTITY', subject)) };
      return alice.engine.checkOwnLog(1, [last]);
    };

    expect(await publish(fromBase64(alice.identityKey))).toEqual([]);
    expect(await publish(hybrid(alice, alice))).toEqual([]);
    expect(await publish(hybrid(alice, other))).toEqual(['own-key-added']);
    expect(await publish(hybrid(other, other))).toEqual(['own-key-added']);
    expect(await publish(fromBase64(other.identityKey))).toEqual(['own-key-added']);
  });

  test('a contact pinned before ML-DSA keys were recorded, or upgrading later, raises no extra notice', async () => {
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    const keys = { userId: 2, identityKey: bob.identityKey, log: [] };

    await alice.engine.checkContacts([keys]);
    expect(await alice.engine.checkContacts([{ ...keys, identityKeyMlDsa: bob.binding.identityKeyMlDsa }]))
      .toEqual([{ userId: 2, notices: [] }]);
  });

  test('a message whose signature names another device is shown as unreadable', async () => {
    const server = new FakeServer();
    const alice = await newDevice(1);
    const bob = await newDevice(2);
    server.members = [[alice], [bob]];
    await reconcile(server, alice);
    await join(server, bob);
    server.members = [[{ ...alice, directoryEntry: { ...alice.directoryEntry, signatureKey: bob.directoryEntry.signatureKey } }],
      [bob]];

    await send(server, alice, { t: 'text', id: 'm1', text: 'hi' });
    const atBob = await sync(server, bob);

    expect(atBob.items.map((item) => item.kind)).toEqual(['notice']);
  });

  describe('threads, mentions, files, disappearing messages and search', () => {
    const FILE = { blobId: 4, key: 'a2V5', name: 'Plan.pdf', type: 'application/pdf', size: 1200 };

    async function pair() {
      const server = new FakeServer();
      const alice = await newDevice(1);
      const bob = await newDevice(2);
      server.members = [[alice], [bob]];
      await reconcile(server, alice);
      await join(server, bob);
      return { server, alice, bob };
    }

    test('thread, mentions and files travel with the message and into the history of a new device', async () => {
      const { server, alice, bob } = await pair();
      await send(server, alice, { t: 'text', id: 'root', text: 'Start' });
      await send(server, alice, { t: 'text', id: 'reply', text: 'See @Bob', thread: 'root', mentions: [2], files: [FILE] });
      await sync(server, bob);

      const [, reply] = await bob.engine.readArchive(CONVERSATION, Infinity, 10);
      expect(reply).toMatchObject({ threadId: 'root', mentions: [2], files: [FILE], expiresAt: null });

      const bob2 = await newDevice(2, bob);
      server.members[1] = [bob, bob2];
      const added = await reconcile(server, alice);
      await join(server, bob2);
      const credentials = await alice.engine.credentialsOf(server.directory(), added!.welcomed);
      for (const chunk of await alice.engine.historyFor(CONVERSATION, null, credentials)) await send(server, alice, chunk);
      await sync(server, bob2);

      const imported = (await bob2.engine.readArchive(CONVERSATION, Infinity, 10)).find((item) => item.id === 'reply');
      expect(imported).toMatchObject({ threadId: 'root', mentions: [2], files: [FILE] });
    });

    test('deleting a message also drops its files', async () => {
      const { server, alice, bob } = await pair();
      await send(server, alice, { t: 'text', id: 'm1', text: '', files: [FILE] });
      await send(server, alice, { t: 'delete', id: 'd1', target: 'm1' });
      await sync(server, bob);

      const [deleted] = await bob.engine.readArchive(CONVERSATION, Infinity, 10);
      expect(deleted).toMatchObject({ deleted: true, files: [] });
    });

    test('a message that arrives already expired is never stored, and a stored one is removed once it expires', async () => {
      const { server, alice, bob } = await pair();
      await send(server, alice, { t: 'text', id: 'late', text: 'gone before it arrived', ttl: 60 });
      const received = await sync(server, bob);
      expect(received.items.filter((item) => item.kind === 'text')).toEqual([]);

      const payload: Payload = { t: 'text', id: 'soon', text: 'short lived', ttl: 1 };
      const encrypted = await alice.engine.encryptPayload(CONVERSATION, payload);
      const seq = server.post(alice, encrypted.epoch, encrypted.body)!;
      await alice.engine.recordSent(CONVERSATION, seq, payload, 1, new Date().toISOString());
      expect(await texts(alice)).toEqual(['gone before it arrived', 'short lived']);

      await new Promise((resolve) => setTimeout(resolve, 1100));

      expect(await texts(alice)).toEqual(['gone before it arrived']);
    });

    test('search finds text and file names regardless of case and accents, newest first', async () => {
      const { server, alice, bob } = await pair();
      await send(server, alice, { t: 'text', id: 'm1', text: 'Spotkanie w ŚRODĘ' });
      await send(server, bob, { t: 'text', id: 'm2', text: 'budget', files: [{ ...FILE, name: 'Środa.xlsx' }] });
      await send(server, bob, { t: 'text', id: 'm3', text: 'unrelated' });
      await send(server, alice, { t: 'delete', id: 'd1', target: 'm1' });
      await sync(server, alice);
      await sync(server, bob);

      expect((await bob.engine.search('sroda', [CONVERSATION], 10)).map((item) => item.id)).toEqual(['m2']);
      expect((await alice.engine.search('  BUDGET ', [CONVERSATION], 10)).map((item) => item.id)).toEqual(['m2']);
      expect(await alice.engine.search('   ', [CONVERSATION], 10)).toEqual([]);
      expect(await alice.engine.search('e', [CONVERSATION], 1)).toHaveLength(1);
    });
  });

  describe('gossip about the key log head', () => {
    const key: LogKey = { keyId: vectors.keyId, publicKey: vectors.publicKey, publicKeyMlDsa: vectors.publicKeyMlDsa, addedAt: '' };
    const head = (index: number): SignedHead =>
      ({ ...vectors.heads[index], signedAt: new Date(vectors.heads[index].signedAt).toISOString() });
    const evidence = (index: number, overrides: Partial<LogEvidence> = {}): LogEvidence =>
      ({ head: head(index), keys: [key], consistency: index === 1 ? { ...vectors.consistency } : null, entries: [], ...overrides });
    const FAKE_ROOT = toBase64(new Uint8Array(32).fill(9));

    async function pair() {
      const server = new FakeServer();
      const alice = await newDevice(1);
      const bob = await newDevice(2);
      server.members = [[alice], [bob]];
      await reconcile(server, alice);
      await join(server, bob);
      return { server, alice, bob };
    }

    const noticeCodes = async (device: Device) =>
      (await device.engine.readArchive(CONVERSATION, Infinity, 100)).filter((m) => m.kind === 'notice').map((m) => m.notice?.code);

    test('a device that knows a head stamps it on what it sends, and a matching head says nothing', async () => {
      const { server, alice, bob } = await pair();
      await alice.engine.checkLog(evidence(0));
      await bob.engine.checkLog(evidence(0));

      await send(server, alice, { t: 'text', id: 'm1', text: 'hello' });
      await sync(server, bob);

      expect(await noticeCodes(bob)).toEqual([]);
      expect(await bob.engine.logClaims()).toEqual([]);
    });

    test('a sender on an older head leaves a claim that must be consistent with the next head', async () => {
      const { server, alice, bob } = await pair();
      await alice.engine.checkLog(evidence(0));
      await send(server, alice, { t: 'text', id: 'm1', text: 'hello' });
      await sync(server, bob);
      expect(await bob.engine.logClaims()).toEqual([{ s: 3, r: vectors.heads[0].rootHash }]);

      const proof = { ...vectors.consistency };
      expect(await bob.engine.checkLog(evidence(1, { consistency: null, claimProofs: [proof] }))).toBe('ok');
      expect(await bob.engine.logClaims()).toEqual([]);
    });

    test('a claim that no proof ties to the current head is a fork', async () => {
      const { server, alice, bob } = await pair();
      await send(server, alice, { t: 'text', id: 'm1', text: 'hello', lh: { s: 3, r: FAKE_ROOT } });
      await sync(server, bob);

      expect(await bob.engine.checkLog(evidence(1, { consistency: null, claimProofs: [{ ...vectors.consistency }] }))).toBe('forked');
      expect(await bob.engine.checkLog(evidence(1, { consistency: null, claimProofs: [{ ...vectors.consistency }] }))).toBe('known-fork');
    });

    test('waits for the proof of a claim without flagging it, and keeps a claim from a head not yet seen', async () => {
      const { server, alice, bob } = await pair();
      await send(server, alice, { t: 'text', id: 'm1', text: 'hello', lh: { s: 3, r: vectors.heads[0].rootHash } });
      await send(server, alice, { t: 'text', id: 'm2', text: 'later', lh: { s: 9, r: FAKE_ROOT } });
      await sync(server, bob);

      expect(await bob.engine.checkLog(evidence(1, { consistency: null }))).toBe('ok');
      expect(await bob.engine.logClaims()).toEqual([{ s: 9, r: FAKE_ROOT }]);
    });

    test('a sender on the same size with another root raises a notice once', async () => {
      const { server, alice, bob } = await pair();
      await bob.engine.checkLog(evidence(0));
      await send(server, alice, { t: 'text', id: 'm1', text: 'hello', lh: { s: 3, r: FAKE_ROOT } });
      await send(server, alice, { t: 'text', id: 'm2', text: 'again', lh: { s: 3, r: FAKE_ROOT } });
      await sync(server, bob);

      expect(await noticeCodes(bob)).toEqual(['log-forked']);
    });

    test('a message with a malformed head claim is unreadable', async () => {
      const { server, alice, bob } = await pair();
      await send(server, alice, { t: 'text', id: 'm1', text: 'hello', lh: { s: 0, r: 'x' } });
      await sync(server, bob);

      expect(await noticeCodes(bob)).toEqual(['undecryptable']);
    });
  });
});
