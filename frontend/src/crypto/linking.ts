import { Aes256Gcm, CipherSuite, DhkemP256HkdfSha256, HkdfSha256 } from '@hpke/core';
import { buffer, fromBase64, toBase64, utf8 } from './bytes';

const CURVE = { name: 'ECDH', namedCurve: 'P-256' } as const;
const suite = new CipherSuite({ kem: new DhkemP256HkdfSha256(), kdf: new HkdfSha256(), aead: new Aes256Gcm() });
const hpkeParams = (id: string, secret: Uint8Array) => ({
  info: utf8('KanbanProject device link v2'), psk: { id: utf8(id), key: secret },
});
const LINK_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const PUBLIC_KEY_BYTES = 65;
const SECRET_BYTES = 32;
const LEGACY_SECRET_BYTES = 16;

const toUrl = (bytes: Uint8Array) => toBase64(bytes).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

const fromUrl = (text: string) => {
  const padded = text.replace(/-/g, '+').replace(/_/g, '/');
  return fromBase64(padded + '='.repeat((4 - (padded.length % 4)) % 4));
};

export interface LinkCode {
  id: string;
  devicePublic: Uint8Array;
  secret: Uint8Array;
}

export const makeLinkCode = (id: string, devicePublic: Uint8Array, secret: Uint8Array): string =>
  `v2.${id}.${toUrl(devicePublic)}.${toUrl(secret)}`;

export function parseLinkCode(input: string): LinkCode | null {
  const trimmed = input.trim();
  const code = trimmed.includes('#') ? trimmed.slice(trimmed.lastIndexOf('#') + 1) : trimmed;
  const v2 = code.startsWith('v2.');
  const [id, key, secretText, ...rest] = (v2 ? code.slice(3) : code).split('.');
  const urlSafe = /^[A-Za-z0-9_-]+$/;
  if (rest.length || !id || !key || !secretText || !LINK_ID.test(id) || !urlSafe.test(key) || !urlSafe.test(secretText)) {
    return null;
  }
  try {
    const devicePublic = fromUrl(key);
    const secret = fromUrl(secretText);
    return devicePublic.length === PUBLIC_KEY_BYTES && devicePublic[0] === 4 && secret.length === (v2 ? SECRET_BYTES : LEGACY_SECRET_BYTES)
      ? { id, devicePublic, secret } : null;
  } catch {
    return null;
  }
}

export interface LinkKeyPair {
  privateKey: CryptoKey;
  publicKey: Uint8Array;
}

export async function newLinkKeyPair(): Promise<LinkKeyPair> {
  const pair = await crypto.subtle.generateKey(CURVE, false, ['deriveBits']);
  return { privateKey: pair.privateKey, publicKey: new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey)) };
}

export const newLinkSecret = (): Uint8Array => crypto.getRandomValues(new Uint8Array(SECRET_BYTES));

async function legacyLinkKey(privateKey: CryptoKey, peerPublic: Uint8Array, linkId: string, secret: Uint8Array): Promise<CryptoKey> {
  const peer = await crypto.subtle.importKey('raw', buffer(peerPublic), CURVE, false, []);
  const shared = await crypto.subtle.deriveBits({ name: 'ECDH', public: peer }, privateKey, 256);
  const base = await crypto.subtle.importKey('raw', shared, 'HKDF', false, ['deriveKey']);
  return crypto.subtle.deriveKey(
    { name: 'HKDF', hash: 'SHA-256', salt: buffer(secret), info: buffer(utf8(`KanbanProject device link v1 ${linkId}`)) },
    base, { name: 'AES-GCM', length: 256 }, false, ['encrypt']);
}

export interface SealedIdentity {
  linkerPublic: Uint8Array;
  sealed: Uint8Array;
}

export async function sealIdentity(code: LinkCode, identityPublic: Uint8Array, pkcs8: Uint8Array): Promise<SealedIdentity> {
  const linkId = code.id;
  const plain = utf8(JSON.stringify({ publicKey: toBase64(identityPublic), pkcs8: toBase64(pkcs8) }));
  if (code.secret.length === SECRET_BYTES) {
    const recipientPublicKey = await suite.kem.deserializePublicKey(code.devicePublic);
    const { enc, ct } = await suite.seal({ recipientPublicKey, ...hpkeParams(linkId, code.secret) }, plain);
    return { linkerPublic: new Uint8Array(enc), sealed: new Uint8Array(ct) };
  }
  if (code.secret.length !== LEGACY_SECRET_BYTES) throw new Error('Invalid link secret');
  // A browser running v1 can still receive an answer to its five-minute code.
  const ephemeral = await newLinkKeyPair();
  const key = await legacyLinkKey(ephemeral.privateKey, code.devicePublic, linkId, code.secret);
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const encrypted = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv: buffer(iv), additionalData: buffer(utf8(linkId)) }, key,
    buffer(plain)));
  const sealed = new Uint8Array(iv.length + encrypted.length);
  sealed.set(iv);
  sealed.set(encrypted, iv.length);
  return { linkerPublic: ephemeral.publicKey, sealed };
}

export interface LinkedIdentity {
  publicKey: Uint8Array;
  pkcs8: Uint8Array;
}

export async function openIdentity(linkId: string, own: LinkKeyPair, secret: Uint8Array, linkerPublic: Uint8Array,
  sealed: Uint8Array): Promise<LinkedIdentity> {
  if (sealed.length < 16) throw new Error('The link answer is truncated');
  if (secret.length !== SECRET_BYTES) throw new Error('Invalid link secret');
  const publicKey = await suite.kem.deserializePublicKey(own.publicKey);
  const plain = await suite.open({
    recipientKey: { privateKey: own.privateKey, publicKey }, enc: linkerPublic, ...hpkeParams(linkId, secret),
  }, sealed);
  const parsed = JSON.parse(new TextDecoder().decode(plain));
  return { publicKey: fromBase64(parsed.publicKey), pkcs8: fromBase64(parsed.pkcs8) };
}
