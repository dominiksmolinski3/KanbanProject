import { Aes128Gcm, CipherSuite, HkdfSha256 } from '@hpke/core';
import { shake256 } from '@noble/hashes/sha3.js';
import { ml_kem768_x25519 as xwing } from '@noble/post-quantum/hybrid.js';
import { getCiphersuiteImpl, type CiphersuiteImpl } from 'ts-mls';

// draft-ietf-mls-pq-ciphersuites: ML-KEM-768 + X25519, AES-128-GCM, SHA-256, Ed25519.
export const DRAFT_SUITE = 0x0010;

const KEM_ID = 0x647a;
const ENC_BYTES = 1120;

type Key = CryptoKey & { bytes: Uint8Array };

const utf8 = (text: string) => new TextEncoder().encode(text);
const uint16 = (value: number) => new Uint8Array([value >> 8, value & 255]);
const buffer = (bytes: Uint8Array) => new Uint8Array(bytes).buffer;
const key = (type: KeyType, bytes: ArrayBuffer | Uint8Array): Key => ({
  type, bytes: new Uint8Array(bytes), algorithm: { name: 'X-Wing' }, extractable: true, usages: [],
});
const pair = (seed: Uint8Array): CryptoKeyPair => ({
  privateKey: key('private', seed), publicKey: key('public', xwing.keygen(seed).publicKey),
});

function labeledDerive(ikm: Uint8Array, label: string, length: number): Uint8Array {
  return shake256(new Uint8Array([
    ...ikm, ...utf8('HPKE-v1'), ...utf8('KEM'), ...uint16(KEM_ID), ...uint16(label.length), ...utf8(label), ...uint16(length),
  ]), { dkLen: length });
}

const kem = {
  id: KEM_ID,
  secretSize: 32,
  encSize: ENC_BYTES,
  publicKeySize: 1216,
  privateKeySize: 32,
  auth: false,
  serializePublicKey: async (k: Key) => buffer(k.bytes),
  deserializePublicKey: async (bytes: ArrayBuffer) => key('public', bytes),
  serializePrivateKey: async (k: Key) => buffer(k.bytes),
  deserializePrivateKey: async (bytes: ArrayBuffer) => key('private', bytes),
  generateKeyPair: async () => pair(crypto.getRandomValues(new Uint8Array(32))),
  deriveKeyPair: async (ikm: ArrayBuffer) => pair(labeledDerive(new Uint8Array(ikm), 'DeriveKeyPair', 32)),
  encap: async ({ recipientPublicKey }: { recipientPublicKey: Key }) => {
    const { cipherText, sharedSecret } = xwing.encapsulate(recipientPublicKey.bytes);
    return { enc: buffer(cipherText), sharedSecret: buffer(sharedSecret) };
  },
  decap: async ({ enc, recipientKey }: { enc: ArrayBuffer; recipientKey: Key }) =>
    buffer(xwing.decapsulate(new Uint8Array(enc), recipientKey.bytes)),
};

export async function draftSuite(): Promise<CiphersuiteImpl> {
  const base = await getCiphersuiteImpl('MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519');
  const suite = new CipherSuite({ kem: kem as never, kdf: new HkdfSha256(), aead: new Aes128Gcm() });
  const none = new ArrayBuffer(0);
  const hpke = {
    ...base.hpke,
    seal: async (recipientPublicKey: Key, plaintext: Uint8Array, info: Uint8Array, aad?: Uint8Array) => {
      const sealed = await suite.seal({ recipientPublicKey, info: buffer(info) }, buffer(plaintext), aad ? buffer(aad) : none);
      return { ct: new Uint8Array(sealed.ct), enc: new Uint8Array(sealed.enc) };
    },
    open: async (recipientKey: Key, enc: Uint8Array, ciphertext: Uint8Array, info: Uint8Array, aad?: Uint8Array) =>
      new Uint8Array(await suite.open(
        { recipientKey, enc: buffer(enc), info: buffer(info) }, buffer(ciphertext), aad ? buffer(aad) : none)),
    exportSecret: async (recipientPublicKey: Key, context: Uint8Array, length: number, info: Uint8Array) => {
      const sender = await suite.createSenderContext({ recipientPublicKey, info: buffer(info) });
      return { enc: new Uint8Array(sender.enc), secret: new Uint8Array(await sender.export(buffer(context), length)) };
    },
    importSecret: async (recipientKey: Key, context: Uint8Array, enc: Uint8Array, length: number, info: Uint8Array) => {
      const recipient = await suite.createRecipientContext({ recipientKey, enc: buffer(enc), info: buffer(info) });
      return new Uint8Array(await recipient.export(buffer(context), length));
    },
    importPrivateKey: async (bytes: Uint8Array) => key('private', bytes),
    importPublicKey: async (bytes: Uint8Array) => key('public', bytes),
    exportPrivateKey: async (k: Key) => k.bytes,
    exportPublicKey: async (k: Key) => k.bytes,
    generateKeyPair: kem.generateKeyPair,
    deriveKeyPair: async (ikm: Uint8Array) => kem.deriveKeyPair(buffer(ikm)),
  };
  return { ...base, id: DRAFT_SUITE, hpke } as unknown as CiphersuiteImpl;
}
