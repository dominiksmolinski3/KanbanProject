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
const SALT = 'a salt of exactly 32 test bytes.';
const pinScalar = (secret: string, userId: number, salt = SALT) =>
  scalar(hmac(sha512, utf8(secret), utf8(`KanbanProject PIN key v2 user ${userId} salt ${salt}`)));

// What the server answers: the x coordinate of k times the blinded point, as ECDH gives it.
const agree = (k: bigint, blinded: Uint8Array): Uint8Array =>
  p256.Point.fromBytes(blinded).multiply(k).toBytes(true).subarray(1);

// The answer as the server encrypts it.
const encrypt = async ({ blinded, kemPublic }: PinQuestion, evaluated: Uint8Array): Promise<PinAnswer> => {
  const { cipherText, sharedSecret } = ml_kem768.encapsulate(kemPublic as Uint8Array);
  const key = await crypto.subtle.importKey('raw', buffer(sharedSecret), 'AES-GCM', false, ['encrypt']);
  const additionalData = buffer(concat(utf8('KanbanProject PIN answer v2'), blinded));
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const sealed = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData }, key, buffer(evaluated));
  return { evaluated: concat(iv, new Uint8Array(sealed)), encapsulation: cipherText };
};

const evaluate = (secret: string, userId: number, { question }: AskedPin): Promise<PinAnswer> =>
  encrypt(question, agree(pinScalar(secret, userId), question.blinded));

const proofOf = async (userId: number, pin: string, secret: string) => {
  const asked = askPin(userId, pin);
  return toHex((await answeredPinKeys(asked, await evaluate(secret, userId, asked))).proof);
};

// The answer PinEvaluator (Java) gave user 7 for the generator, with the secret "test-pin-secret" and SALT.
const SERVER_ANSWER = {
  kemSeed: new Uint8Array(64).fill(7),
  evaluated: 'KTQDBlUkLtCs8nu2sYIgIYWBEkfXcTn/uiCeKcL/D6w4Y4xpzJdcAWiOLfT8lqvOTnLreHa44m+LYbyn',
  encapsulation: 'UsQiej7QFE8Kds11TLFTc8xNd0frDYhIZS1RhWCOfe5xAYzKkwuaN6Pf3utwwWUdQzHPoIqi3cdSJ9OiMiNQNVomrqQLKaa/dHVRjks+A+NgxajFeOJJas3XB28E2kVvbonaXT3NW0bs54GFVOayXN5uZEnajDn6Aqj8F6KtBFMQchGsQ8KGUtM05ZAxy8lGPrYgOhit8NRsePg4AuxAIDeywW3F2EXViRfHJ9n5sAPzdEuYmQtXoIhnZDz0hkODtuDwT1WESagL9V6/Cxna6LkR9ms/A3tqXtyiVO+uN5X6soQjPcURhZLd2mEV+UlM4jaFvDaf+bx62R834ApUr78fSnXA+fUYm6vuAiGieXJIJPmarY+d+nwEx7J0NcibIdkIhqT8XhxpWYm0g05qRuAgDrVqJnJTiPUkuLuyp6aFCj6uBTglY3YV+9q79Eky2AAL5ABS/x9el2GJirmMMaY1eHUbteZfoqqk4SlMPnsQgaKzBfhEMkBm4m/KWX6WgT/c9aPUgClofHKyQ748kc6nvdXY1OEex7FYPNJVRKf/5NU9qFNlbz/HD0gIAiaozCWMlI9qiTJWFqQilQfrSwgK/WGuVD3Uu+IIlvQkIKh8pqASCcigOxCgYh3AQ29goJF7VqinNUSWgZjFMyziDOsu7+q88gN9dW5HR4/gFCpfgH7S5smzwyMY8Rv8VjEMJcXXJ+UzrNuE8n1XBo9xgm2o3fF3BfFaR9p/oyY19GTK3L5wJYY5YmVovycmQDu8OMsjiOiFQHBgTbklA1ZQsvJZFFsuEgW+FKTGIknBUvszf4nQD8aAXrzvTYhsxfG7R3xW+HFa5BT/c8NSJnqb2uCiFXMw4XnV100gKCDG3wCPAtxK1g4HP9WUT+rjeZeyLUdtURjvKPUTqMCGj6KjYBZmst2KPasXPfRlDjMthiCnCPuU9uBLA2gFO5cQArx76gxtmahE9YdxOcbsUIhddl1HIMH9xXzbmvLNdMYJPbz2hyKep9HiTnnw94VrYCp/CO0ps/lY0ceowtN9VAw8X04ytmeRneumzDTkjFytY8ElehqO9AjT79CBVG7Kt2A9HXy1x09RM/8aFoW19pE5P6yzf3Y3F9SwvLVTxOGydHSA87CEHFayZzn2ztbcgDHHqDQ3zr4Ue0Cy2NewbGqgX/OysT1IQFgDmZdPxd5gygP1IzPVcTIoQ0SSQWb8TyEPv4ad2V3Z/rCR5KSolXF6i0Xfy7PqVNaRxbLhJsEq7axHr0TO5+CAoXpsvq99mMs1xraGrTS3G2cqJFUvqlqUc6VlEJVR/fR3ucUqClkbB+Z6v8BRkceB4vzAjWfeFEDN7jhMVAwMBZ2uwzSA6ldY3ak+RwaDP9Rzpp+9pfFC+VREvMVc6xEIiEYY2lg5ttypMifJaGdOX8r2bowiV08nkjjOhDy9n2m8tPZcpQcTrts=',
};

describe('the PIN exchange', () => {
  test('matches the server vectors in PinEvaluatorTest', () => {
    expect(toHex(agree(v1Scalar('test-pin-secret'), GENERATOR)))
      .toBe('9dc2918299876cd3b23bf5dab8d64878b286c1a79edbc9c0ccbe517643d67eb8');
    expect(toHex(agree(pinScalar('test-pin-secret', 7), GENERATOR)))
      .toBe('2c5196bbdb981981dc2e07ceff1b137a261ad1a14ea78815a7468cf512d8fa97');
  });

  test('opens an answer the server made', async () => {
    const { publicKey, secretKey } = ml_kem768.keygen(SERVER_ANSWER.kemSeed);
    const asked: AskedPin = {
      question: { blinded: GENERATOR, kemPublic: publicKey }, version: 'v2', blind: 1n, kemSecret: secretKey,
    };

    const { proof } = await answeredPinKeys(asked, {
      evaluated: fromBase64(SERVER_ANSWER.evaluated), encapsulation: fromBase64(SERVER_ANSWER.encapsulation),
    });

    expect(toHex(proof)).toBe(toHex(hkdf(sha256, agree(pinScalar('test-pin-secret', 7), GENERATOR),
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
    const evaluated = agree(pinScalar('s', 7), asked.question.blinded);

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
