/**
 * @jest-environment node
 */
import { toHex, utf8 } from '../../crypto/bytes';
import { V1_BOB_STATE_HEX, V1_MESSAGE_FROM_ALICE_HEX, V1_MESSAGE_PLAINTEXT } from '../../testFixtures/mlsV1State';
import { HYBRID_SUITE } from '../../crypto/constants';
import { ciphersuite, createKeyPackages, type DeviceSecrets } from '../../crypto/keys';
import {
  commitChanges,
  decodeKeyPackage,
  decodeState,
  encodeState,
  encrypt,
  foundGroup,
  groupEpoch,
  groupName,
  groupSuite,
  joinFromWelcome,
  receive,
  roster,
  type CredentialCheck,
} from '../../crypto/groups';

const text = (bytes: Uint8Array) => new TextDecoder().decode(bytes);
const fromHex = (hex: string) => Uint8Array.from(hex.match(/../g)!, (pair) => parseInt(pair, 16));

async function device(userId: number): Promise<DeviceSecrets> {
  const { signKey, publicKey } = await (await ciphersuite()).signature.keygen();
  return { signKey, signatureKey: publicKey, credential: utf8(`u${userId}.${toHex(crypto.getRandomValues(new Uint8Array(16)))}`) };
}

async function keyPackageOf(secrets: DeviceSecrets, suite?: number) {
  const [generated] = await createKeyPackages(secrets, 1, false, suite);
  return {
    publicPackage: decodeKeyPackage(generated.upload.data),
    privatePackage: { ...generated.secret, signaturePrivateKey: secrets.signKey },
  };
}

const anyone: CredentialCheck = () => true;

describe('MLS groups', () => {
  test('a hybrid group survives storage, and its members add, rename and talk', async () => {
    const [alice, bob, carol] = [await device(1), await device(2), await device(3)];
    const bobPackage = await keyPackageOf(bob, HYBRID_SUITE);
    const carolPackage = await keyPackageOf(carol, HYBRID_SUITE);

    const founded = await foundGroup(utf8('group-1'), alice, 'Launch', anyone, HYBRID_SUITE);
    const added = await commitChanges(founded, { add: [bobPackage.publicPackage] }, anyone);
    const joined = await joinFromWelcome(added.welcome!, bobPackage.publicPackage, bobPackage.privatePackage, anyone);
    const bobState = await decodeState(encodeState(joined));
    expect([groupSuite(added.state), groupSuite(bobState)]).toEqual([HYBRID_SUITE, HYBRID_SUITE]);

    const byBob = await commitChanges(bobState, { add: [carolPackage.publicPackage], name: 'Relaunch' }, anyone);
    const carolState = await joinFromWelcome(byBob.welcome!, carolPackage.publicPackage, carolPackage.privatePackage, anyone);
    const atAlice = await receive(added.state, byBob.commit, anyone);
    expect(groupName(atAlice.state)).toBe('Relaunch');

    const sent = await encrypt(carolState, utf8('hello'), anyone);
    const read = await receive(atAlice.state, sent.body, anyone);
    expect(read.kind === 'application' && text(read.plaintext)).toBe('hello');
  });

  test('a founder adds two devices, all three read each other, a rename travels in the group context, and a removed device reads nothing after', async () => {
    const alice = await device(1);
    const bob = await device(2);
    const carol = await device(3);
    const bobPackage = await keyPackageOf(bob);
    const carolPackage = await keyPackageOf(carol);

    let aliceState = await foundGroup(utf8('group-1'), alice, 'Launch', anyone);
    expect(groupEpoch(aliceState)).toBe(0);
    expect(groupName(aliceState)).toBe('Launch');

    const added = await commitChanges(aliceState, { add: [bobPackage.publicPackage, carolPackage.publicPackage] }, anyone);
    aliceState = added.state;
    expect(groupEpoch(aliceState)).toBe(1);
    expect(added.welcome).not.toBeNull();

    let bobState = await joinFromWelcome(added.welcome!, bobPackage.publicPackage, bobPackage.privatePackage, anyone);
    let carolState = await joinFromWelcome(added.welcome!, carolPackage.publicPackage, carolPackage.privatePackage, anyone);
    expect(groupName(bobState)).toBe('Launch');
    expect(roster(bobState).map((leaf) => text(leaf.credential))).toEqual(
      [alice, bob, carol].map((each) => text(each.credential)));

    const hello = await encrypt(aliceState, utf8('hello'), anyone);
    aliceState = hello.state;
    const atBob = await receive(bobState, hello.body, anyone);
    expect(atBob.kind).toBe('application');
    bobState = atBob.state;
    expect(atBob.kind === 'application' && text(atBob.plaintext)).toBe('hello');

    const renamed = await commitChanges(bobState, { name: 'Relaunch' }, anyone);
    bobState = renamed.state;
    aliceState = (await receive(aliceState, renamed.commit, anyone)).state;
    carolState = (await receive(carolState, renamed.commit, anyone)).state;
    expect(groupName(carolState)).toBe('Relaunch');

    const carolLeaf = roster(aliceState).find((leaf) => text(leaf.credential) === text(carol.credential))!;
    const removal = await commitChanges(aliceState, { remove: [carolLeaf.leafIndex] }, anyone);
    aliceState = removal.state;
    bobState = (await receive(bobState, removal.commit, anyone)).state;
    expect(roster(bobState)).toHaveLength(2);

    const secret = await encrypt(aliceState, utf8('after carol left'), anyone);
    await expect(receive(carolState, secret.body, anyone)).rejects.toThrow();
    const atBobAgain = await receive(bobState, secret.body, anyone);
    expect(atBobAgain.kind === 'application' && text(atBobAgain.plaintext)).toBe('after carol left');
  });

  test('a stored state decodes into one that still decrypts', async () => {
    const alice = await device(1);
    const bob = await device(2);
    const bobPackage = await keyPackageOf(bob);
    const added = await commitChanges(await foundGroup(utf8('group-2'), alice, null, anyone),
      { add: [bobPackage.publicPackage] }, anyone);
    const bobState = await joinFromWelcome(added.welcome!, bobPackage.publicPackage, bobPackage.privatePackage, anyone);

    const restored = await decodeState(encodeState(bobState));
    const message = await encrypt(added.state, utf8('still here'), anyone);
    const received = await receive(restored, message.body, anyone);

    expect(received.kind === 'application' && text(received.plaintext)).toBe('still here');
    expect(groupName(restored)).toBeNull();
  });

  test('a group state stored by ts-mls 1.x migrates into one that decrypts the next message and stores as the new format', async () => {
    const migrated = await decodeState(fromHex(V1_BOB_STATE_HEX));
    expect(groupEpoch(migrated)).toBe(1);
    expect(roster(migrated).map((leaf) => text(leaf.credential))).toEqual(['alice', 'bob']);

    const received = await receive(migrated, fromHex(V1_MESSAGE_FROM_ALICE_HEX), anyone);
    expect(received.kind === 'application' && text(received.plaintext)).toBe(V1_MESSAGE_PLAINTEXT);

    const again = await decodeState(encodeState(received.state));
    expect(groupEpoch(again)).toBe(1);
  });

  test('a join refuses a tree holding a credential the check rejects', async () => {
    const alice = await device(1);
    const bob = await device(2);
    const bobPackage = await keyPackageOf(bob);
    const added = await commitChanges(await foundGroup(utf8('group-3'), alice, null, anyone),
      { add: [bobPackage.publicPackage] }, anyone);
    const refuseAlice: CredentialCheck = (credential) => text(credential) !== text(alice.credential);

    await expect(joinFromWelcome(added.welcome!, bobPackage.publicPackage, bobPackage.privatePackage, refuseAlice))
      .rejects.toThrow();
  });
});
