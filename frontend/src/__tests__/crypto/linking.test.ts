/**
 * @jest-environment node
 */
import { buffer, toBase64, utf8 } from '../../crypto/bytes';
import { createDeviceVault, NoLinkError } from '../../crypto/deviceVault';
import { memoryKeyStore } from '../../crypto/keyStore';
import {
  makeLinkCode,
  newLinkKeyPair,
  newLinkSecret,
  openIdentity,
  parseLinkCode,
  sealIdentity,
} from '../../crypto/linking';

const ID = '3f2b8c1e-4d5a-4b6c-8d7e-9f0a1b2c3d4e';

describe('link codes', () => {
  test('a code round-trips, also when it arrives inside an address', async () => {
    const pair = await newLinkKeyPair();
    const secret = newLinkSecret();
    const code = makeLinkCode(ID, pair.publicKey, secret);

    for (const input of [code, `  ${code}\n`, `/link#${code}`]) {
      expect(parseLinkCode(input)).toEqual({ id: ID, devicePublic: pair.publicKey, secret });
    }
  });

  test.each([
    ['empty', ''],
    ['no key', ID],
    ['not an id', 'abc.AAAA.BBBB'],
    ['extra part', `${ID}.AAAA.BBBB.CCCC`],
    ['bad characters', `${ID}.@@@.###`],
    ['short key', `${ID}.AAAA.AAAAAAAAAAAAAAAAAAAAAA`],
  ])('refuses a malformed code: %s', (_name, input) => {
    expect(parseLinkCode(input)).toBeNull();
  });

  test('refuses a code whose key is not an uncompressed point or whose secret is short', async () => {
    const pair = await newLinkKeyPair();
    const code = makeLinkCode(ID, pair.publicKey, newLinkSecret());
    const [version, id, key] = code.split('.');
    const compressed = Uint8Array.from(pair.publicKey);
    compressed[0] = 2;

    expect(parseLinkCode(makeLinkCode(id, compressed, newLinkSecret()))).toBeNull();
    expect(parseLinkCode(`${version}.${id}.${key}.AAAA`)).toBeNull();
  });
});

describe('handing over an identity', () => {
  const identity = { publicKey: new Uint8Array([1, 2, 3]), pkcs8: new Uint8Array([9, 8, 7, 6]) };

  async function handOver() {
    const own = await newLinkKeyPair();
    const secret = newLinkSecret();
    const code = parseLinkCode(makeLinkCode(ID, own.publicKey, secret))!;
    const sealed = await sealIdentity(code, identity.publicKey, identity.pkcs8);
    return { own, secret, sealed };
  }

  test('the original receiver can decrypt an answer to a legacy code', async () => {
    const own = await newLinkKeyPair();
    const secret = crypto.getRandomValues(new Uint8Array(16));
    const base64url = (bytes: Uint8Array) => toBase64(bytes).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
    const legacy = `${ID}.${base64url(own.publicKey)}.${base64url(secret)}`;
    expect(parseLinkCode(`v2.${legacy}`)).toBeNull();
    expect(parseLinkCode(makeLinkCode(ID, own.publicKey, newLinkSecret()).slice(3))).toBeNull();

    const { linkerPublic, sealed } = await sealIdentity(parseLinkCode(legacy)!, identity.publicKey, identity.pkcs8);
    const peer = await crypto.subtle.importKey('raw', buffer(linkerPublic), { name: 'ECDH', namedCurve: 'P-256' }, false, []);
    const shared = await crypto.subtle.deriveBits({ name: 'ECDH', public: peer }, own.privateKey, 256);
    const base = await crypto.subtle.importKey('raw', shared, 'HKDF', false, ['deriveKey']);
    const key = await crypto.subtle.deriveKey({
      name: 'HKDF', hash: 'SHA-256', salt: secret, info: buffer(utf8(`KanbanProject device link v1 ${ID}`)),
    }, base, { name: 'AES-GCM', length: 256 }, false, ['decrypt']);
    const plain = await crypto.subtle.decrypt({
      name: 'AES-GCM', iv: buffer(sealed.subarray(0, 12)), additionalData: buffer(utf8(ID)),
    }, key, buffer(sealed.subarray(12)));
    expect(JSON.parse(new TextDecoder().decode(plain))).toEqual({
      publicKey: toBase64(identity.publicKey), pkcs8: toBase64(identity.pkcs8),
    });
  });

  test('only the device that made the code opens it', async () => {
    const { own, secret, sealed } = await handOver();

    expect(await openIdentity(ID, own, secret, sealed.linkerPublic, sealed.sealed)).toEqual(identity);
    await expect(openIdentity(ID, await newLinkKeyPair(), secret, sealed.linkerPublic, sealed.sealed)).rejects.toThrow();
  });

  test('a server that never saw the secret cannot forge an answer, and an answer is bound to its link', async () => {
    const { own, secret, sealed } = await handOver();
    const forged = await sealIdentity(
      { id: ID, devicePublic: own.publicKey, secret: newLinkSecret() }, new Uint8Array([6]), new Uint8Array([6]));

    await expect(openIdentity(ID, own, secret, forged.linkerPublic, forged.sealed)).rejects.toThrow();
    await expect(openIdentity('00000000-0000-4000-8000-000000000000', own, secret, sealed.linkerPublic, sealed.sealed))
      .rejects.toThrow();
  });

  test('a changed byte and a truncated answer are refused', async () => {
    const { own, secret, sealed } = await handOver();
    const tampered = sealed.sealed.slice();
    tampered[tampered.length - 1] ^= 1;

    await expect(openIdentity(ID, own, secret, sealed.linkerPublic, tampered)).rejects.toThrow();
    await expect(openIdentity(ID, own, secret, sealed.linkerPublic, sealed.sealed.slice(0, 8))).rejects.toThrow('truncated');
  });
});

describe('linking through the vault', () => {
  test('a device that holds the identity lets a new one adopt it, and the new one then registers as the same account', async () => {
    const existing = createDeviceVault(memoryKeyStore());
    const { publicKey } = await existing.createIdentity();
    await existing.prepareDevice(1, 1);
    await existing.commitDevice(10, 1);
    const fresh = createDeviceVault(memoryKeyStore());

    const begun = await fresh.beginLink();
    const code = parseLinkCode(makeLinkCode(ID, begun.publicKey, begun.secret))!;
    const sealed = await existing.sealIdentityForLink(code);
    await fresh.completeLink(ID, sealed.linkerPublic, sealed.sealed);

    const prepared = await fresh.prepareDevice(1, 1);
    expect(prepared.identitySignature.length).toBeGreaterThan(0);
    const device = await fresh.commitDevice(11, 2);
    expect(device).toMatchObject({ userId: 1, deviceId: 11 });
    expect(publicKey.length).toBeGreaterThan(0);
  });

  test('completing without having begun, or twice, is refused, and forgetting drops a pending link', async () => {
    const vault = createDeviceVault(memoryKeyStore());
    await expect(vault.completeLink(ID, new Uint8Array(65), new Uint8Array(40))).rejects.toBeInstanceOf(NoLinkError);

    await vault.beginLink();
    await vault.forget();
    await expect(vault.completeLink(ID, new Uint8Array(65), new Uint8Array(40))).rejects.toBeInstanceOf(NoLinkError);
  });
});
