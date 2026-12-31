import { Aes128Gcm, CipherSuite, HkdfSha256 } from '@hpke/core';
import { shake256 } from '@noble/hashes/sha3.js';
import { ml_kem768_x25519 as xwing } from '@noble/post-quantum/hybrid.js';
import type { CiphersuiteImpl } from 'ts-mls';
import { buffer, concat, randomBytes, utf8 } from './bytes';
import { HYBRID_SUITE } from './constants';

// ts-mls's own X-Wing suites derive key pairs differently from draft-ietf-mls-pq-ciphersuites, so other
// MLS implementations refuse their commits. interop/openmls checks this one.
type Hpke = CiphersuiteImpl['hpke'];
type PublicKey = Awaited<ReturnType<Hpke['importPublicKey']>>;
type PrivateKey = Awaited<ReturnType<Hpke['importPrivateKey']>>;
type KemKey = CryptoKey & { bytes: Uint8Array };

const KEM_ID = 0x647a;
const SEED_BYTES = 32;

const uint16 = (value: number) => new Uint8Array([value >> 8, value & 255]);

const importKey = <T extends CryptoKey>(type: KeyType, bytes: Uint8Array | ArrayBuffer): T => ({
  type, bytes: new Uint8Array(bytes), algorithm: { name: 'X-Wing' }, extractable: true, usages: [],
}) as unknown as T;
const publicKey = (bytes: Uint8Array | ArrayBuffer) => importKey<PublicKey>('public', bytes);
const privateKey = (bytes: Uint8Array | ArrayBuffer) => importKey<PrivateKey>('private', bytes);
const bytesOf = (key: CryptoKey) => (key as KemKey).bytes;

const keyPair = (seed: Uint8Array) => ({ privateKey: privateKey(seed), publicKey: publicKey(xwing.keygen(seed).publicKey) });

export function deriveSeed(ikm: Uint8Array): Uint8Array {
  const label = utf8('DeriveKeyPair');
  return shake256(concat(ikm, utf8('HPKE-v1'), utf8('KEM'), uint16(KEM_ID), uint16(label.length), label,
    uint16(SEED_BYTES)), { dkLen: SEED_BYTES });
}

const kem = {
  id: KEM_ID,
  secretSize: 32,
  encSize: 1120,
  publicKeySize: 1216,
  privateKeySize: SEED_BYTES,
  auth: false,
  serializePublicKey: async (key: CryptoKey) => buffer(bytesOf(key)),
  deserializePublicKey: async (bytes: ArrayBuffer) => publicKey(bytes),
  serializePrivateKey: async (key: CryptoKey) => buffer(bytesOf(key)),
  deserializePrivateKey: async (bytes: ArrayBuffer) => privateKey(bytes),
  generateKeyPair: async () => keyPair(randomBytes(SEED_BYTES)),
  deriveKeyPair: async (ikm: ArrayBuffer) => keyPair(deriveSeed(new Uint8Array(ikm))),
  encap: async ({ recipientPublicKey }: { recipientPublicKey: CryptoKey }) => {
    const { cipherText, sharedSecret } = xwing.encapsulate(bytesOf(recipientPublicKey));
    return { enc: buffer(cipherText), sharedSecret: buffer(sharedSecret) };
  },
  decap: async ({ enc, recipientKey }: { enc: ArrayBuffer; recipientKey: CryptoKey }) =>
    buffer(xwing.decapsulate(new Uint8Array(enc), bytesOf(recipientKey))),
};

export function hybridSuite(base: CiphersuiteImpl): CiphersuiteImpl {
  const suite = new CipherSuite({ kem: kem as never, kdf: new HkdfSha256(), aead: new Aes128Gcm() });
  const optional = (aad?: Uint8Array) => (aad ? buffer(aad) : new ArrayBuffer(0));
  const hpke: Hpke = {
    ...base.hpke,
    async seal(recipientPublicKey, plaintext, info, aad) {
      const { ct, enc } = await suite.seal({ recipientPublicKey, info: buffer(info) }, buffer(plaintext), optional(aad));
      return { ct: new Uint8Array(ct), enc: new Uint8Array(enc) };
    },
    async open(recipientKey, enc, ciphertext, info, aad) {
      return new Uint8Array(await suite.open(
        { recipientKey, enc: buffer(enc), info: buffer(info) }, buffer(ciphertext), optional(aad)));
    },
    async exportSecret(recipientPublicKey, exporterContext, length, info) {
      const sender = await suite.createSenderContext({ recipientPublicKey, info: buffer(info) });
      return { enc: new Uint8Array(sender.enc), secret: new Uint8Array(await sender.export(buffer(exporterContext), length)) };
    },
    async importSecret(recipientKey, exporterContext, enc, length, info) {
      const recipient = await suite.createRecipientContext({ recipientKey, enc: buffer(enc), info: buffer(info) });
      return new Uint8Array(await recipient.export(buffer(exporterContext), length));
    },
    importPrivateKey: async (bytes) => privateKey(bytes),
    importPublicKey: async (bytes) => publicKey(bytes),
    exportPrivateKey: async (key) => bytesOf(key),
    exportPublicKey: async (key) => bytesOf(key),
    generateKeyPair: kem.generateKeyPair,
    deriveKeyPair: async (ikm) => keyPair(deriveSeed(ikm)),
  };
  return { ...base, id: HYBRID_SUITE, hpke };
}
