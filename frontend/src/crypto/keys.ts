import {
  defaultCapabilities,
  defaultCredentialTypes,
  encode,
  generateKeyPackageWithKey,
  getCiphersuiteImpl,
  makeKeyPackageRef,
  mlsMessageEncoder,
  protocolVersions,
  wireformats,
  type Capabilities,
  type CiphersuiteImpl,
  type Credential,
} from 'ts-mls';
import { ml_dsa65 } from '@noble/post-quantum/ml-dsa.js';
import { buffer, concat, randomBytes, toHex, utf8 } from './bytes';
import { CLASSIC_SUITE, HYBRID_SUITE } from './constants';
import { hybridSuite } from './hybridSuite';

const CLASSIC_SUITE_NAME = 'MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519';

export const GROUP_NAME_EXTENSION = 0xf0a1;

// These labels must match IdentitySignatures on the server, byte for byte.
export const DEVICE_SIGNATURE_LABEL = 'KanbanProject messaging device v1';
export const PIN_SIGNATURE_LABEL = 'KanbanProject messaging PIN v1';
export const RECOVERY_SIGNATURE_LABEL = 'KanbanProject messaging recovery v1';
export const DEVICE_SIGNATURE_LABEL_ML_DSA = 'KanbanProject messaging device v2 ML-DSA-65';
export const PIN_SIGNATURE_LABEL_ML_DSA = 'KanbanProject messaging PIN v2 ML-DSA-65';
export const RECOVERY_SIGNATURE_LABEL_ML_DSA = 'KanbanProject messaging recovery v2 ML-DSA-65';
export const BINDING_LABEL = 'KanbanProject messaging identity binding v2 Ed25519';
export const BINDING_LABEL_ML_DSA = 'KanbanProject messaging identity binding v2 ML-DSA-65';

const ML_DSA_SEED_INFO = utf8('KanbanProject identity ML-DSA-65 seed v1');
const ED25519_SEED_MARKER = [0x04, 0x22, 0x04, 0x20];

const RECOVERY_SALT = utf8('KanbanProject recovery key v1');
const IDENTITY_WRAP_INFO = utf8('identity key');
const IV_BYTES = 12;
const KEY_PACKAGE_LIFETIME_SECONDS = 90 * 24 * 60 * 60;

export class RecoveryKeyMismatchError extends Error {
  constructor() {
    super('RecoveryKeyMismatch');
    this.name = 'RecoveryKeyMismatchError';
  }
}

export interface WrappedIdentity {
  publicKey: Uint8Array;
  wrappedPrivate: Uint8Array;
}

export interface DeviceSecrets {
  signKey: Uint8Array;
  signatureKey: Uint8Array;
  credential: Uint8Array;
}

export interface KeyPackageUpload {
  ref: Uint8Array;
  data: Uint8Array;
  lastResort: boolean;
  suite: number;
}

export interface KeyPackagePrivate {
  initPrivateKey: Uint8Array;
  hpkePrivateKey: Uint8Array;
}

export interface GeneratedKeyPackage {
  upload: KeyPackageUpload;
  secret: KeyPackagePrivate;
}

const suites = new Map<number, Promise<CiphersuiteImpl>>();

async function loadSuite(id: number): Promise<CiphersuiteImpl> {
  if (id === CLASSIC_SUITE) return getCiphersuiteImpl(CLASSIC_SUITE_NAME);
  if (id === HYBRID_SUITE) return hybridSuite(await ciphersuite());
  throw new Error(`Unknown cipher suite ${id}`);
}

export function ciphersuite(id = CLASSIC_SUITE): Promise<CiphersuiteImpl> {
  let suite = suites.get(id);
  if (!suite) {
    suite = loadSuite(id);
    suites.set(id, suite);
  }
  return suite;
}

export const messagingCapabilities = (): Capabilities => {
  const capabilities = defaultCapabilities();
  return {
    ...capabilities,
    ciphersuites: [...capabilities.ciphersuites, HYBRID_SUITE],
    extensions: [...capabilities.extensions, GROUP_NAME_EXTENSION],
  };
};

export async function seal(key: CryptoKey, plaintext: Uint8Array, associated: Uint8Array): Promise<Uint8Array> {
  const iv = randomBytes(IV_BYTES);
  const sealed = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv: buffer(iv), additionalData: buffer(associated) }, key, buffer(plaintext));
  return concat(iv, new Uint8Array(sealed));
}

export async function open(key: CryptoKey, sealed: Uint8Array, associated: Uint8Array): Promise<Uint8Array> {
  const opened = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: buffer(sealed.subarray(0, IV_BYTES)), additionalData: buffer(associated) },
    key, buffer(sealed.subarray(IV_BYTES)));
  return new Uint8Array(opened);
}

export const newStorageKey = (): Promise<CryptoKey> =>
  crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);

export async function recoveryWrappingKey(recoveryKey: string): Promise<CryptoKey> {
  const material = await crypto.subtle.importKey('raw', buffer(utf8(recoveryKey)), 'HKDF', false, ['deriveKey']);
  return crypto.subtle.deriveKey(
    { name: 'HKDF', hash: 'SHA-256', salt: buffer(RECOVERY_SALT), info: buffer(IDENTITY_WRAP_INFO) },
    material, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
}

export const importIdentity = (pkcs8: Uint8Array): Promise<CryptoKey> =>
  crypto.subtle.importKey('pkcs8', buffer(pkcs8), 'Ed25519', false, ['sign']);

export async function createIdentity(): Promise<{ publicKey: Uint8Array; pkcs8: Uint8Array }> {
  const pair = await crypto.subtle.generateKey('Ed25519', true, ['sign', 'verify']) as CryptoKeyPair;
  return {
    publicKey: new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey)),
    pkcs8: new Uint8Array(await crypto.subtle.exportKey('pkcs8', pair.privateKey)),
  };
}

export const wrapIdentity = (wrappingKey: CryptoKey, publicKey: Uint8Array, pkcs8: Uint8Array): Promise<Uint8Array> =>
  seal(wrappingKey, pkcs8, publicKey);

export async function openIdentity(wrappingKey: CryptoKey, identity: WrappedIdentity): Promise<Uint8Array> {
  try {
    const pkcs8 = await open(wrappingKey, identity.wrappedPrivate, identity.publicKey);
    await importIdentity(pkcs8);
    return pkcs8;
  } catch {
    throw new RecoveryKeyMismatchError();
  }
}

export async function signWithIdentity(pkcs8: Uint8Array, payload: Uint8Array): Promise<Uint8Array> {
  return new Uint8Array(await crypto.subtle.sign('Ed25519', await importIdentity(pkcs8), buffer(payload)));
}

function ed25519Seed(pkcs8: Uint8Array): Uint8Array {
  for (let i = 0; i + ED25519_SEED_MARKER.length + 32 <= pkcs8.length; i++) {
    if (ED25519_SEED_MARKER.every((byte, offset) => pkcs8[i + offset] === byte)) {
      return pkcs8.slice(i + ED25519_SEED_MARKER.length, i + ED25519_SEED_MARKER.length + 32);
    }
  }
  throw new Error('Not an Ed25519 PKCS#8 key');
}

export interface MlDsaKeys {
  publicKey: Uint8Array;
  secretKey: Uint8Array;
}

export async function mlDsaIdentity(pkcs8: Uint8Array): Promise<MlDsaKeys> {
  const material = await crypto.subtle.importKey('raw', buffer(ed25519Seed(pkcs8)), 'HKDF', false, ['deriveBits']);
  const seed = await crypto.subtle.deriveBits(
    { name: 'HKDF', hash: 'SHA-256', salt: buffer(new Uint8Array(32)), info: buffer(ML_DSA_SEED_INFO) }, material, 256);
  return ml_dsa65.keygen(new Uint8Array(seed));
}

export const signWithMlDsa = (keys: MlDsaKeys, payload: Uint8Array): Uint8Array =>
  ml_dsa65.sign(payload, keys.secretKey);

export const mlDsaHolds = (publicKey: Uint8Array, signature: Uint8Array, payload: Uint8Array): boolean => {
  try {
    return ml_dsa65.verify(signature, payload, publicKey);
  } catch {
    return false;
  }
};

export const bindingPayload = (label: string, publicKey: Uint8Array, publicKeyMlDsa: Uint8Array): Uint8Array =>
  concat(utf8(label), publicKey, publicKeyMlDsa);

export interface IdentityBinding {
  publicKeyMlDsa: Uint8Array;
  bindingSignature: Uint8Array;
  bindingSignatureMlDsa: Uint8Array;
}

export async function bindIdentity(publicKey: Uint8Array, pkcs8: Uint8Array): Promise<IdentityBinding> {
  const mlDsa = await mlDsaIdentity(pkcs8);
  return {
    publicKeyMlDsa: mlDsa.publicKey,
    bindingSignature: await signWithIdentity(pkcs8, bindingPayload(BINDING_LABEL, publicKey, mlDsa.publicKey)),
    bindingSignatureMlDsa: signWithMlDsa(mlDsa, bindingPayload(BINDING_LABEL_ML_DSA, publicKey, mlDsa.publicKey)),
  };
}

export interface DualSignature {
  signature: Uint8Array;
  signatureMlDsa: Uint8Array;
}

async function signBoth(pkcs8: Uint8Array, label: string, labelMlDsa: string, ...parts: Uint8Array[]):
  Promise<DualSignature> {
  return {
    signature: await signWithIdentity(pkcs8, concat(utf8(label), ...parts)),
    signatureMlDsa: signWithMlDsa(await mlDsaIdentity(pkcs8), concat(utf8(labelMlDsa), ...parts)),
  };
}

export const signPinWrap = (pkcs8: Uint8Array, wrappedPrivate: Uint8Array, verifier: Uint8Array) =>
  signBoth(pkcs8, PIN_SIGNATURE_LABEL, PIN_SIGNATURE_LABEL_ML_DSA, wrappedPrivate, verifier);

export const signRecoveryWrap = (pkcs8: Uint8Array, wrappedPrivate: Uint8Array) =>
  signBoth(pkcs8, RECOVERY_SIGNATURE_LABEL, RECOVERY_SIGNATURE_LABEL_ML_DSA, wrappedPrivate);

export const signDeviceKey = (pkcs8: Uint8Array, signatureKey: Uint8Array, credential: Uint8Array) =>
  signBoth(pkcs8, DEVICE_SIGNATURE_LABEL, DEVICE_SIGNATURE_LABEL_ML_DSA, signatureKey, credential);

export const deviceSignaturePayloadMlDsa = (signatureKey: Uint8Array, credential: Uint8Array): Uint8Array =>
  concat(utf8(DEVICE_SIGNATURE_LABEL_ML_DSA), signatureKey, credential);

export const pinSignaturePayload = (wrappedPrivate: Uint8Array, verifier: Uint8Array): Uint8Array =>
  concat(utf8(PIN_SIGNATURE_LABEL), wrappedPrivate, verifier);

export const recoverySignaturePayload = (wrappedPrivate: Uint8Array): Uint8Array =>
  concat(utf8(RECOVERY_SIGNATURE_LABEL), wrappedPrivate);

export const deviceSignaturePayload = (signatureKey: Uint8Array, credential: Uint8Array): Uint8Array =>
  concat(utf8(DEVICE_SIGNATURE_LABEL), signatureKey, credential);

export async function createDevice(userId: number, identity: Uint8Array):
  Promise<{ secrets: DeviceSecrets; identitySignature: Uint8Array; identitySignatureMlDsa: Uint8Array }> {
  const impl = await ciphersuite();
  const { signKey, publicKey } = await impl.signature.keygen();
  const credential = utf8(`u${userId}.${toHex(randomBytes(16))}`);
  const signed = await signDeviceKey(identity, publicKey, credential);
  return {
    secrets: { signKey, signatureKey: publicKey, credential },
    identitySignature: signed.signature,
    identitySignatureMlDsa: signed.signatureMlDsa,
  };
}

export async function createKeyPackages(device: DeviceSecrets, count: number, lastResort: boolean, suite = CLASSIC_SUITE,
  now = Date.now()): Promise<GeneratedKeyPackage[]> {
  const impl = await ciphersuite(suite);
  const credential: Credential = { credentialType: defaultCredentialTypes.basic, identity: device.credential };
  const seconds = Math.floor(now / 1000);
  const lifetime = { notBefore: BigInt(seconds - 3600), notAfter: BigInt(seconds + KEY_PACKAGE_LIFETIME_SECONDS) };
  const generated: GeneratedKeyPackage[] = [];
  for (let i = 0; i < count; i++) {
    const { publicPackage, privatePackage } = await generateKeyPackageWithKey({
      credential,
      capabilities: messagingCapabilities(),
      lifetime,
      signatureKeyPair: { signKey: device.signKey, publicKey: device.signatureKey },
      cipherSuite: impl,
    });
    generated.push({
      upload: {
        ref: await makeKeyPackageRef(publicPackage, impl.hash),
        data: encode(mlsMessageEncoder, {
          keyPackage: publicPackage, wireformat: wireformats.mls_key_package, version: protocolVersions.mls10,
        }),
        lastResort,
        suite,
      },
      secret: { initPrivateKey: privatePackage.initPrivateKey, hpkePrivateKey: privatePackage.hpkePrivateKey },
    });
  }
  return generated;
}
