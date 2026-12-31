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
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const sealed = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData }, key, buffer(evaluated));
  return { evaluated: concat(iv, new Uint8Array(sealed)), encapsulation: cipherText };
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
  evaluated: 'd5vd36t8ZqxiEpLYO4cGCiCsdM5U1SlvDAYgo1kP3g+K0gCD9TyU1PVxtnHK3VbvdaRnop2kdWy+dEPx',
  encapsulation: '/xAoKL+VDz9hWWNvCJ/SjSExGlGLiddMi021z0pv171/wl/DPozg/UgjgC7u5xm5bBSKPTUDJmd/xi3Ou8VYcM9EgEDdSfJ+w72S3ub+4rXGphMW08bAxvZZCflf3Ck7KRK9fCJ/vMzXe4vlUvAQ+mHS7mspH0kMOwdbbB1kQMtkPgnyhLQ8icRh8bElR8+N5sCctvwz7JRi+jUhMQiHz/aOunSn4aI2QQsbbxYpdPURHMhc8wx0hmsUYMCceCSRd7Bf2Nf2kZb/2KOdiyr7t/oynUVcFCTLMHlQmyuwcapv6ijfMkCKty5FFu7e0ie1Jg9MhgTHnUToQ9C4trotQynKpzKLfCqc+FfHyelMCqPmAoOaN+z/yeG8MeeWFCzck6XSy6AGdiIA6X2PlVGqRZILGm57GktQ5O2HBrqcH8Qr1DL/yzeDiKAxC7vgvQVxxZUunV63CO3Yo9tOYV4QgLhaV70TkbSHG4KBlPVHYIiFnQvi2U0sQnLDvh28deGnm9kbnxA663MUYY7Bw7fZPmg8W7b1ocz6sPdoSWYEul2djqjx4UBiJr41kKfRwrzjoT/+l4xelOa0k5/x+1h+dnbuSakmm+1KM3H8hC0ypllWE//1sL2++e9f1rw58DieXfYexuWfL10CKAX0pi5cRRmW4xRENZbT0rJrRGI685ca8iEW9TWFCOWHcFrZd2D9sexjdvLGI+/wL8Q+9eq/Z0elu92WhDpYLcSkCh4sh1tA0E4tsXqVQMoC1UE/nN7kxarok374KX7mVw/qNlDFKcTp95ewii+6nudYe4h5r1nAjbJU8/+eDNcKY1RLlYuiApfftlsJGixwMDNm46dgd3m8XoL/9zBDcHjhRYBEMlma2xogs0n9co2vd1/k1rXMvGUDbwJXCDGuS8W6zdeWprt2eDdvwCDZlFEU15rzam6u1DFnC11ckrwPwopYk23EpatNlZyj+CD9tvBCw+MSv/Q2JI25BjLkEbc2PLJW+++6PbDQumPsvJFRo1iCzCmot5F8Ab2zxmiR5j6NC41m+BeZWhdVPgEc2DwXAf6pajZSHAdJPqV2xJkgYqI2YOL1Jj2u8GIwf0YtbWmrHGLwhCsRapYipYebOh8LpsY0/xojmSkd+5URtuMCuVd+qIE1+BDKhnVedUEGiJFogTowc+/JeijXag9FDlG4n4QOlxGvoliRyqLQCm/wrlqdwFxxih6T+HDbX2wgb7da9h9fwVnZafPprbRrt0ISlz9jIU5aRzSYj6ENH3vIiJnrgCP3hi4bt+WDRNu2luE7dxIMZ2HyD4fn2vv/acSezDi5Yh9fm5USQtO6LdMqOR5OkwMSkgH7Owys9RQqZI3Ih2HHthYJ+aQtf3rWWH9DUQFZflBuyoxcFIvVPHqpWy+LEfw+yr5NA6WjVzUhLdP3jTtsO/o3SGR8bxT76nLiYKZj39I=',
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
