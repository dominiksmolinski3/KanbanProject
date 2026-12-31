import { p256, p256_hasher } from '@noble/curves/nist.js';
import { bytesToNumberBE } from '@noble/curves/utils.js';
import { ml_kem768 } from '@noble/post-quantum/ml-kem.js';
import { buffer, concat, randomBytes, utf8 } from './bytes';
import { PIN_EVALUATOR_VERSION, type PinVersion } from './constants';

export const PIN_LENGTH = 6;

const DST = {
  v1: utf8('KanbanProject-PIN-V1-P256_XMD:SHA-256_SSWU_RO_'),
  v2: utf8('KanbanProject-PIN-V2-P256_XMD:SHA-256_SSWU_RO_'),
};
const PIN_SALT = { v1: utf8('KanbanProject PIN v1'), v2: utf8('KanbanProject PIN v2') };
const ANSWER_LABEL = utf8('KanbanProject PIN answer v2');
const NONCE_BYTES = 12;
const Fn = p256.Point.Fn;

export const isPin = (pin: string): boolean => new RegExp(`^\\d{${PIN_LENGTH}}$`).test(pin);

export interface PinQuestion {
  blinded: Uint8Array;
  kemPublic: Uint8Array | null;
}

export interface PinAnswer {
  evaluated: Uint8Array;
  encapsulation: Uint8Array | null;
}

export interface AskedPin {
  question: PinQuestion;
  version: PinVersion;
  blind: bigint;
  kemSecret: Uint8Array | null;
}

export function askPin(userId: number, pin: string, version = PIN_EVALUATOR_VERSION): AskedPin {
  const point = p256_hasher.hashToCurve(utf8(`${userId}:${pin}`), { DST: DST[version] });
  let blind = 0n;
  while (blind === 0n) {
    blind = Fn.create(bytesToNumberBE(randomBytes(48)));
  }
  const kem = version === 'v1' ? null : ml_kem768.keygen();
  return {
    question: { blinded: point.multiply(blind).toBytes(false), kemPublic: kem?.publicKey ?? null },
    version,
    blind,
    kemSecret: kem?.secretKey ?? null,
  };
}

async function openAnswer(asked: AskedPin, answer: PinAnswer): Promise<Uint8Array> {
  if (!asked.kemSecret) return answer.evaluated;
  if (!answer.encapsulation) throw new Error('The answer is not encrypted');
  const shared = ml_kem768.decapsulate(answer.encapsulation, asked.kemSecret);
  const key = await crypto.subtle.importKey('raw', buffer(shared), 'AES-GCM', false, ['decrypt']);
  return new Uint8Array(await crypto.subtle.decrypt({
    name: 'AES-GCM',
    iv: buffer(answer.evaluated.subarray(0, NONCE_BYTES)),
    additionalData: buffer(concat(ANSWER_LABEL, asked.question.blinded)),
  }, key, buffer(answer.evaluated.subarray(NONCE_BYTES))));
}

export async function answeredPinKeys(asked: AskedPin, answer: PinAnswer): Promise<PinKeys> {
  return pinKeys(unblindPin(await openAnswer(asked, answer), asked.blind), asked.version);
}

// The server answers with the x coordinate of an ECDH; either y gives the same x once unblinded.
function unblindPin(evaluated: Uint8Array, blind: bigint): Uint8Array {
  const point = p256.Point.fromBytes(concat(new Uint8Array([0x02]), evaluated));
  return point.multiply(Fn.inv(blind)).toBytes(true).subarray(1);
}

export interface PinKeys {
  wrappingKey: CryptoKey;
  proof: Uint8Array;
}

async function pinKeys(secret: Uint8Array, version: PinVersion): Promise<PinKeys> {
  const salt = buffer(PIN_SALT[version]);
  const material = await crypto.subtle.importKey('raw', buffer(secret), 'HKDF', false, ['deriveKey', 'deriveBits']);
  const wrappingKey = await crypto.subtle.deriveKey(
    { name: 'HKDF', hash: 'SHA-256', salt, info: buffer(utf8('identity key')) },
    material, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
  const proof = new Uint8Array(await crypto.subtle.deriveBits(
    { name: 'HKDF', hash: 'SHA-256', salt, info: buffer(utf8('pin proof')) }, material, 256));
  return { wrappingKey, proof };
}

export async function proofVerifier(proof: Uint8Array): Promise<Uint8Array> {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', buffer(proof)));
}
