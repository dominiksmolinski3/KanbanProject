import { safetyNumber, safetyNumberGroups } from '../../crypto/safetyNumber';
import { toBase64 } from '../../crypto/bytes';

const key = (fill: number, length = 32) => new Uint8Array(length).fill(fill);

const alice = { userId: 1, identityKey: key(1) };
const bob = { userId: 2, identityKey: key(2) };

describe('the safety number', () => {
  test('is sixty digits in twelve groups, the same from either side and for either encoding', () => {
    const number = safetyNumber(alice, bob);

    expect(number).toMatch(/^\d{60}$/);
    expect(safetyNumberGroups(number)).toHaveLength(12);
    expect(safetyNumber(bob, alice)).toBe(number);
    expect(safetyNumber({ ...alice, identityKey: toBase64(alice.identityKey) }, bob)).toBe(number);
  });

  test('of a classical account stays what it was before ML-DSA keys existed', () => {
    expect(safetyNumber({ ...alice, identityKeyMlDsa: null }, bob)).toBe(safetyNumber(alice, bob));
  });

  test('changes when an account adds an ML-DSA key, and again when that key is swapped', () => {
    const classical = safetyNumber(alice, bob);
    const hybrid = safetyNumber({ ...alice, identityKeyMlDsa: key(3, 1952) }, bob);
    const swapped = safetyNumber({ ...alice, identityKeyMlDsa: key(4, 1952) }, bob);

    expect(hybrid).not.toBe(classical);
    expect(swapped).not.toBe(hybrid);
    expect(safetyNumber(bob, { ...alice, identityKeyMlDsa: toBase64(key(3, 1952)) })).toBe(hybrid);
  });
});
