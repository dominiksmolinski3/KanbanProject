/**
 * @jest-environment node
 */
import { hkdf } from '@noble/hashes/hkdf.js';
import { hmac } from '@noble/hashes/hmac.js';
import { sha256, sha512 } from '@noble/hashes/sha2.js';
import { p256 } from '@noble/curves/nist.js';
import { ml_kem768 } from '@noble/post-quantum/ml-kem.js';
import {
  answeredPinKeys, askPin, isPin, proofVerifier, type AskedPin, type PinAnswer, type PinQuestion,
} from '../../crypto/pin';
import { buffer, concat, fromBase64, toHex, utf8 } from '../../crypto/bytes';

const Fn = p256.Point.Fn;
const GENERATOR = p256.Point.BASE.toBytes(false);

// The same derivations as PinEvaluator on the server.
const scalar = (hashed: Uint8Array): bigint => (BigInt(`0x${toHex(hashed)}`) % (Fn.ORDER - 1n)) + 1n;
const v1Scalar = (secret: string) => scalar(sha256(utf8(`KanbanProject PIN key v1${secret}`)));
const accountScalar = (secret: string, userId: number) =>
  scalar(hmac(sha512, utf8(secret), utf8(`KanbanProject PIN key v2 user ${userId}`)));

// What the server answers: the x coordinate of k times the blinded point, as ECDH gives it.
const agree = (k: bigint, blinded: Uint8Array): Uint8Array =>
  p256.Point.fromBytes(blinded).multiply(k).toBytes(true).subarray(1);

// The answer as the server encrypts it.
const encrypt = async ({ blinded, kemPublic }: PinQuestion, evaluated: Uint8Array): Promise<PinAnswer> => {
  const { cipherText, sharedSecret } = ml_kem768.encapsulate(kemPublic as Uint8Array);
  const key = await crypto.subtle.importKey('raw', buffer(sharedSecret), 'AES-GCM', false, ['encrypt']);
  const additionalData = buffer(concat(utf8('KanbanProject PIN answer v2'), blinded));
  const sealed = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv: new Uint8Array(12), additionalData }, key, buffer(evaluated));
  return { evaluated: new Uint8Array(sealed), encapsulation: cipherText };
};

const evaluate = (secret: string, userId: number, { question }: AskedPin): Promise<PinAnswer> =>
  encrypt(question, agree(accountScalar(secret, userId), question.blinded));

const proofOf = async (userId: number, pin: string, secret: string) => {
  const asked = askPin(userId, pin);
  return toHex((await answeredPinKeys(asked, await evaluate(secret, userId, asked))).proof);
};

// The answer PinEvaluator (Java) gave user 7 for the generator, with the secret "test-pin-secret".
const SERVER_ANSWER = {
  kemSeed: new Uint8Array(64).fill(7),
  evaluated: 'kfl+sRFBWkByVlgYhMnOuegjllc3KQgTdBt2WYyDXvEg+2Y8zRPeXOySdFWggEZ4',
  encapsulation: 'mfCotvoaBTVy+mApIkKkb3XXe2uqgRFN3R5W4GfARaXPcbKZ0pbKHC5+nM76j1UHBou3V/qJeT3lvyK+R2s3sN4061U+27FqP2b7QcOpH060P+e5mH/bnurAqrx7Sn3v5NxXYhK92Ih0WUsBfVjtkNkMFtgJjSJAtwC2kZXCMSE3OSgOLNhv5B8XjUPvuN7PMTvYicW3CgUe8dtAKcpcSeiLrBFnguBY+ImskGlCZ6mCCS5K6IT2gguHsYEqJjVOxwl8FCaefkLlpNEBjqfoerMD64VpcA61RuVucpKpfqaehJhF1yd8vYRzHL9uloi6kMMwXbVrPQ3B7M/5Ae/WLzp/lO8GcqfnSciGIdP4a3fEYyx3RhH7u5Fk7P0dXvGELW2tEJa47yY/M/MfOOZO1zX4DfsgH7SdzY+bf7+H7uz8XT/XE4vOqG35SNlDNZum+jHxbCDuO8nTX5NbHAoWdvF5aspbfCO5mdwI5HMGdH97q+TKFnhH4WPASmZQvMZKsqdmMzSru4HTAx7K2hEOl/sSXljviYS0KUeSrrdnilihiyLwYqG3xdfIZD/ZG0u2PVQN8R6rN5w8waKah85e9K1uaNNfqOfRYzaOtmd8OLFt+8LL2lNOjK+QownimhaLnBNvFJwLIF1stZbva8S2BEo/aXA4KY+vV6hkh6GomIHlSIBu8ity/oZS0+D8mfsJ3mODoh980MZHvSBSXoSORMDIG3EzQuK7KRNOInFAY9szJTT7sOPdd2tbAiAE1xrLvvLZjdxxxjTUEbhEptK5J5FVEIDWud0gtAB8i15JSt5h8dYpeP3qtNB4P3y9KyNL5sCPevFAyGwme4tN1emq7E2MsIlVrK+uMaAbYyv4eaem7dwbDztxDGzYeWAulSXEUkojhUK4xRBSYzLDAcS5TaSXHZ+v30iJ67ochlQCZIeM35YFkBXTYjzqX58BeifZP0QiZei5sgWvnyxMnGLvmA5WikjXWXljsofNd0nyhr9qlAbPFQ4c3hj5jz3/Uh9N2oD9pW8Nq9WyEHFghr2qNG4GSFPC4LmT17XAEx/NYaPuoYHjjbPVGsHquyNLMbG8vyyk+iVpbuSG8YQkQ3TcwtQavnfuO+L0R2BSE4a8FzDQRxd0c10PludWhcL/UQbMbLh/eGS05u4NrGfnikoCYeYndNtllUw3dX29y19f6Sr0A842yFz57Q+2nJMnytFQ4UNuh3TFQRxqfAff5IeG/g2b8pFri0G8sQgYTmZJNbZ93K2SE1GuaFjw5klDHVK2Xr213HKhco0VySLUMaDv7u7O5ap+BDlz/RyRcno+AI6ea2yAlOldSzY0hGlN5nRYOrJh/r4iEZZ2lq7cW9MdCAJwWoOCNx+go+DqVk2limwRakypFS6vKJ4+XWE+iO4A+cqkpxfmrIU+KfkEDICAc62e3HhcMzvEPOECLkY0K+A=',
};

describe('the PIN exchange', () => {
  test('matches the server vectors in PinEvaluatorTest', () => {
    expect(toHex(agree(v1Scalar('test-pin-secret'), GENERATOR)))
      .toBe('9dc2918299876cd3b23bf5dab8d64878b286c1a79edbc9c0ccbe517643d67eb8');
    expect(toHex(agree(accountScalar('test-pin-secret', 7), GENERATOR)))
      .toBe('041d4b0520c13e6a5e206f3e40ec93c3823dbf2e5d1e35f5ac22cf74da8f2c45');
  });

  test('opens an answer the server made', async () => {
    const { publicKey, secretKey } = ml_kem768.keygen(SERVER_ANSWER.kemSeed);
    const asked: AskedPin = {
      question: { blinded: GENERATOR, kemPublic: publicKey }, version: 'v2', blind: 1n, kemSecret: secretKey,
    };

    const { proof } = await answeredPinKeys(asked, {
      evaluated: fromBase64(SERVER_ANSWER.evaluated), encapsulation: fromBase64(SERVER_ANSWER.encapsulation),
    });

    expect(toHex(proof)).toBe(toHex(hkdf(sha256, agree(accountScalar('test-pin-secret', 7), GENERATOR),
      utf8('KanbanProject PIN v2'), utf8('pin proof'), 32)));
  });

  test('gives the same secret for the same PIN whatever the blind, so the server never sees the PIN', async () => {
    expect(toHex(askPin(7, '123456').question.blinded)).not.toBe(toHex(askPin(7, '123456').question.blinded));
    expect(await proofOf(7, '123456', 's')).toBe(await proofOf(7, '123456', 's'));
  });

  test('gives a different secret for another PIN, another account or another server secret', async () => {
    const reference = await proofOf(7, '123456', 's');

    expect(await proofOf(7, '123457', 's')).not.toBe(reference);
    expect(await proofOf(8, '123456', 's')).not.toBe(reference);
    expect(await proofOf(7, '123456', 't')).not.toBe(reference);
  });

  test('asks with a new key every time, and takes no answer meant for another question', async () => {
    const asked = askPin(7, '123456');
    const other = askPin(7, '123456');
    const answer = await evaluate('s', 7, asked);

    expect(toHex(asked.question.kemPublic as Uint8Array)).not.toBe(toHex(other.question.kemPublic as Uint8Array));
    await expect(answeredPinKeys(other, answer)).rejects.toThrow();
    await expect(answeredPinKeys({ ...asked, question: { ...asked.question, blinded: other.question.blinded } }, answer))
      .rejects.toThrow();
  });

  test('takes no unencrypted answer to a v2 question', async () => {
    const asked = askPin(7, '123456');
    const evaluated = agree(accountScalar('s', 7), asked.question.blinded);

    await expect(answeredPinKeys(asked, { evaluated, encapsulation: null })).rejects.toThrow('not encrypted');
  });

  test('still derives the keys of a PIN that was set with v1', async () => {
    const asked = askPin(7, '123456', 'v1');
    const { proof } = await answeredPinKeys(asked, {
      evaluated: agree(v1Scalar('test-pin-secret'), asked.question.blinded), encapsulation: null,
    });

    expect(asked.question.kemPublic).toBeNull();
    expect(toHex(proof)).toBe('290674a9b0a56ddf95a96d2a97fde4c2933bec8a633656b6b886f82d62706971');
  });

  test('derives a wrapping key and a proof, and the server stores only a hash of the proof', async () => {
    const asked = askPin(7, '123456');
    const keys = await answeredPinKeys(asked, await evaluate('s', 7, asked));

    expect(keys.wrappingKey.extractable).toBe(false);
    expect(toHex(await proofVerifier(keys.proof))).not.toBe(toHex(keys.proof));
    expect(await proofVerifier(keys.proof)).toHaveLength(32);
  });

  test('accepts exactly six digits', () => {
    expect(isPin('012345')).toBe(true);
    expect(isPin('12345')).toBe(false);
    expect(isPin('1234567')).toBe(false);
    expect(isPin('12345a')).toBe(false);
  });
});
