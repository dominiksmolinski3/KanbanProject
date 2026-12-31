/**
 * @jest-environment node
 */
import { ciphersuites, decode, defaultCredentialTypes, makeKeyPackageRef, mlsMessageDecoder, wireformats } from 'ts-mls';
import { CLASSIC_SUITE, HYBRID_SUITE } from '../../crypto/constants';
import {
  BINDING_LABEL,
  BINDING_LABEL_ML_DSA,
  bindIdentity,
  bindingPayload,
  ciphersuite,
  createDevice,
  createIdentity,
  deviceSignaturePayloadMlDsa,
  mlDsaHolds,
  mlDsaIdentity,
  signPinWrap,
  signRecoveryWrap,
  createKeyPackages,
  deviceSignaturePayload,
  open,
  newStorageKey,
  openIdentity,
  pinSignaturePayload,
  recoverySignaturePayload,
  recoveryWrappingKey,
  seal,
  signWithIdentity,
  wrapIdentity,
  RecoveryKeyMismatchError,
} from '../../crypto/keys';
import { generateRecoveryKey, normalizeRecoveryKey, recoveryKeyGroups, RECOVERY_KEY_LENGTH } from '../../crypto/recoveryKey';
import { buffer, concat, fromBase64, toBase64, utf8 } from '../../crypto/bytes';
import { keyFingerprint } from '../../crypto/fingerprint';

const verifyWith = async (publicKey: Uint8Array, signature: Uint8Array, payload: Uint8Array) => {
  const key = await crypto.subtle.importKey('raw', buffer(publicKey), 'Ed25519', false, ['verify']);
  return crypto.subtle.verify('Ed25519', key, buffer(signature), buffer(payload));
};

describe('recovery keys', () => {
  test('are 52 symbols from an alphabet without look-alike characters, in 13 groups of 4', () => {
    const key = generateRecoveryKey();

    expect(key).toHaveLength(RECOVERY_KEY_LENGTH);
    expect(key).toMatch(/^[A-HJ-NP-Z2-9]{52}$/);
    expect(recoveryKeyGroups(key)).toHaveLength(13);
    expect(recoveryKeyGroups(key).join('')).toBe(key);
  });

  test('recovers an identity wrapped with a legacy 48-symbol key', async () => {
    const key = normalizeRecoveryKey(Array(12).fill('abcd').join(' - '));
    if (key === null) throw new Error('Legacy recovery key rejected');
    const publicKey = fromBase64('f9s/oMF9wbVPhjTZ8vhDvtRL9kFPeKJbu+2WagDTJM8=');
    const wrappedPrivate = fromBase64('Edxwgp/U5JAaYT5KqedZ0Szx7pkNJZFGjQcNJCRfm96SNaO6J7CVQ+vWKPxpA7CYbN7qGCLyGmEwONg5hNx1K+zxsvaeg++ZRbvI+w==');
    const identity = await openIdentity(await recoveryWrappingKey(key), { publicKey, wrappedPrivate });
    const payload = utf8('recovered');
    expect(await verifyWith(publicKey, await signWithIdentity(identity, payload), payload)).toBe(true);
  });

  test('are not the same twice', () => {
    expect(generateRecoveryKey()).not.toBe(generateRecoveryKey());
  });

  test('read back however they were typed, and refuse anything that cannot be one', () => {
    const key = generateRecoveryKey();
    const typed = recoveryKeyGroups(key).join(' - ').toLowerCase();

    expect(normalizeRecoveryKey(typed)).toBe(key);
    expect(normalizeRecoveryKey(key.slice(1))).toBeNull();
    expect(normalizeRecoveryKey(`${key.slice(1)}0`)).toBeNull();
    expect(normalizeRecoveryKey(`${key.slice(1)}O`)).toBeNull();
  });
});

describe('the identity key', () => {
  test('is wrapped so that only the same recovery key opens it', async () => {
    const recoveryKey = generateRecoveryKey();
    const created = await createIdentity();
    const wrappedPrivate = await wrapIdentity(await recoveryWrappingKey(recoveryKey), created.publicKey, created.pkcs8);

    expect(created.publicKey).toHaveLength(32);
    const opened = await openIdentity(await recoveryWrappingKey(recoveryKey), { publicKey: created.publicKey, wrappedPrivate });
    const payload = utf8('proof');
    expect(await verifyWith(created.publicKey, await signWithIdentity(opened, payload), payload)).toBe(true);

    await expect(openIdentity(await recoveryWrappingKey(generateRecoveryKey()), { publicKey: created.publicKey, wrappedPrivate }))
      .rejects.toBeInstanceOf(RecoveryKeyMismatchError);
  });

  test('is bound to its own public key, so a wrapped key moved under another public key does not open', async () => {
    const wrappingKey = await recoveryWrappingKey(generateRecoveryKey());
    const first = await createIdentity();
    const second = await createIdentity();
    const wrappedPrivate = await wrapIdentity(wrappingKey, first.publicKey, first.pkcs8);

    await expect(openIdentity(wrappingKey, { publicKey: second.publicKey, wrappedPrivate }))
      .rejects.toBeInstanceOf(RecoveryKeyMismatchError);
  });

  test('signs PIN and recovery uploads under labels of their own', async () => {
    const created = await createIdentity();
    const wrapped = new Uint8Array([1, 2]);
    const verifier = new Uint8Array(32).fill(7);

    const pinSignature = await signWithIdentity(created.pkcs8, pinSignaturePayload(wrapped, verifier));
    const recoverySignature = await signWithIdentity(created.pkcs8, recoverySignaturePayload(wrapped));

    expect(new TextDecoder().decode(pinSignaturePayload(wrapped, verifier).subarray(0, 30))).toBe('KanbanProject messaging PIN v1');
    expect(new TextDecoder().decode(recoverySignaturePayload(wrapped).subarray(0, 35))).toBe('KanbanProject messaging recovery v1');
    expect(await verifyWith(created.publicKey, pinSignature, pinSignaturePayload(wrapped, verifier))).toBe(true);
    expect(await verifyWith(created.publicKey, recoverySignature, pinSignaturePayload(wrapped, verifier))).toBe(false);
  });
});

describe('a device', () => {
  test('carries a credential naming its account and a signature from the identity key', async () => {
    const identity = await createIdentity();
    const { secrets, identitySignature } = await createDevice(42, identity.pkcs8);

    expect(new TextDecoder().decode(secrets.credential)).toMatch(/^u42\.[0-9a-f]{32}$/);
    expect(secrets.signatureKey).toHaveLength(32);
    expect(identitySignature).toHaveLength(64);
    expect(await verifyWith(identity.publicKey, identitySignature,
      deviceSignaturePayload(secrets.signatureKey, secrets.credential))).toBe(true);
  });

  test('signs a payload the server can rebuild: the label, then the device key, then the credential', () => {
    const payload = deviceSignaturePayload(new Uint8Array([1, 2]), utf8('u1.x'));

    expect(new TextDecoder().decode(payload.subarray(0, 33))).toBe('KanbanProject messaging device v1');
    expect(Array.from(payload.subarray(33, 35))).toEqual([1, 2]);
    expect(new TextDecoder().decode(payload.subarray(35))).toBe('u1.x');
  });
});

describe('the ML-DSA identity key', () => {
  test('is the same for the same Ed25519 key, wherever it is derived, and different for another', async () => {
    const identity = await createIdentity();
    const again = await mlDsaIdentity(identity.pkcs8.slice());
    const other = await mlDsaIdentity((await createIdentity()).pkcs8);

    expect((await mlDsaIdentity(identity.pkcs8)).publicKey).toEqual(again.publicKey);
    expect(again.publicKey).toHaveLength(1952);
    expect(other.publicKey).not.toEqual(again.publicKey);
  });

  test('comes back from a recovery wrap made before the upgrade', async () => {
    const identity = await createIdentity();
    const wrappingKey = await recoveryWrappingKey(generateRecoveryKey());
    const wrapped = await wrapIdentity(wrappingKey, identity.publicKey, identity.pkcs8);

    const restored = await openIdentity(wrappingKey, { publicKey: identity.publicKey, wrappedPrivate: wrapped });

    expect((await mlDsaIdentity(restored)).publicKey).toEqual((await mlDsaIdentity(identity.pkcs8)).publicKey);
  });

  test('is bound to the Ed25519 key by a signature from each, under labels of their own', async () => {
    const identity = await createIdentity();
    const binding = await bindIdentity(identity.publicKey, identity.pkcs8);
    const payload = (label: string) => bindingPayload(label, identity.publicKey, binding.publicKeyMlDsa);

    expect(await verifyWith(identity.publicKey, binding.bindingSignature, payload(BINDING_LABEL))).toBe(true);
    expect(mlDsaHolds(binding.publicKeyMlDsa, binding.bindingSignatureMlDsa, payload(BINDING_LABEL_ML_DSA))).toBe(true);
    expect(mlDsaHolds(binding.publicKeyMlDsa, binding.bindingSignatureMlDsa, payload(BINDING_LABEL))).toBe(false);
  });

  test('signs devices, PIN and recovery wraps next to Ed25519, each under its v2 label', async () => {
    const identity = await createIdentity();
    const { publicKey } = await mlDsaIdentity(identity.pkcs8);
    const { secrets, identitySignature, identitySignatureMlDsa } = await createDevice(7, identity.pkcs8);
    const pin = await signPinWrap(identity.pkcs8, utf8('wrapped'), new Uint8Array(32));
    const recovery = await signRecoveryWrap(identity.pkcs8, utf8('wrapped'));

    expect(await verifyWith(identity.publicKey, identitySignature,
      deviceSignaturePayload(secrets.signatureKey, secrets.credential))).toBe(true);
    expect(mlDsaHolds(publicKey, identitySignatureMlDsa,
      deviceSignaturePayloadMlDsa(secrets.signatureKey, secrets.credential))).toBe(true);
    expect(await verifyWith(identity.publicKey, pin.signature,
      pinSignaturePayload(utf8('wrapped'), new Uint8Array(32)))).toBe(true);
    expect(mlDsaHolds(publicKey, pin.signatureMlDsa,
      concat(utf8('KanbanProject messaging PIN v2 ML-DSA-65'), utf8('wrapped'), new Uint8Array(32)))).toBe(true);
    expect(await verifyWith(identity.publicKey, recovery.signature, recoverySignaturePayload(utf8('wrapped')))).toBe(true);
    expect(mlDsaHolds(publicKey, recovery.signatureMlDsa,
      concat(utf8('KanbanProject messaging recovery v2 ML-DSA-65'), utf8('wrapped')))).toBe(true);
  });
});

describe('key packages', () => {
  test('are RFC 9420 key packages signed by the device key, with the reference the server indexes', async () => {
    const identity = await createIdentity();
    const { secrets } = await createDevice(7, identity.pkcs8);
    const now = Date.UTC(2026, 10, 19);
    const [generated] = await createKeyPackages(secrets, 1, false, CLASSIC_SUITE, now);

    const decoded = decode(mlsMessageDecoder, generated.upload.data);
    if (!decoded || decoded.wireformat !== wireformats.mls_key_package) throw new Error('not a key package');
    expect(decoded.keyPackage.cipherSuite).toBe(ciphersuites.MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519);
    expect(Array.from(decoded.keyPackage.leafNode.signaturePublicKey)).toEqual(Array.from(secrets.signatureKey));
    expect(decoded.keyPackage.leafNode.credential).toEqual({ credentialType: defaultCredentialTypes.basic, identity: secrets.credential });
    expect(decoded.keyPackage.leafNode.lifetime.notAfter - decoded.keyPackage.leafNode.lifetime.notBefore)
      .toBe(BigInt(90 * 24 * 3600 + 3600));
    const impl = await ciphersuite();
    expect(Array.from(generated.upload.ref)).toEqual(Array.from(await makeKeyPackageRef(decoded.keyPackage, impl.hash)));
    expect(generated.upload.lastResort).toBe(false);
    expect(generated.secret.initPrivateKey.length).toBeGreaterThan(0);
  });

  test('can be made for the hybrid suite', async () => {
    const identity = await createIdentity();
    const { secrets } = await createDevice(7, identity.pkcs8);
    const [{ upload }] = await createKeyPackages(secrets, 1, false, HYBRID_SUITE);

    const decoded = decode(mlsMessageDecoder, upload.data);
    if (!decoded || decoded.wireformat !== wireformats.mls_key_package) throw new Error('not a key package');
    expect(upload.suite).toBe(HYBRID_SUITE);
    expect(decoded.keyPackage.cipherSuite).toBe(HYBRID_SUITE);
    expect(decoded.keyPackage.initKey).toHaveLength(1216);
    expect(decoded.keyPackage.leafNode.capabilities.ciphersuites).toEqual(expect.arrayContaining([CLASSIC_SUITE, HYBRID_SUITE]));
  });

  test('each have their own reference', async () => {
    const identity = await createIdentity();
    const { secrets } = await createDevice(7, identity.pkcs8);
    const packages = await createKeyPackages(secrets, 3, true);

    expect(new Set(packages.map(({ upload }) => toBase64(upload.ref))).size).toBe(3);
    expect(packages.every(({ upload }) => upload.lastResort)).toBe(true);
  });
});

describe('sealing local secrets', () => {
  test('opens only with the same key and the same label', async () => {
    const key = await newStorageKey();
    const sealed = await seal(key, utf8('secret'), utf8('label'));

    expect(new TextDecoder().decode(await open(key, sealed, utf8('label')))).toBe('secret');
    await expect(open(key, sealed, utf8('other'))).rejects.toThrow();
    await expect(open(await newStorageKey(), sealed, utf8('label'))).rejects.toThrow();
  });
});

describe('fingerprints', () => {
  test('show the first 16 bytes of a key as eight groups of hex', () => {
    const key = new Uint8Array(32).map((_, index) => index);

    expect(keyFingerprint(key)).toBe('0001 0203 0405 0607 0809 0a0b 0c0d 0e0f');
    expect(keyFingerprint(toBase64(key))).toBe(keyFingerprint(fromBase64(toBase64(key))));
  });
});
