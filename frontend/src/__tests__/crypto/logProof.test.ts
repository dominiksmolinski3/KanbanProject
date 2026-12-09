/**
 * @jest-environment node
 */
import { keyLogVectors } from '../../testFixtures/keyLogVectors';
import { memoryArchive } from '../../crypto/archive';
import { fromBase64, toBase64 } from '../../crypto/bytes';
import { createMessagingEngine, type LogEvidence } from '../../crypto/engine';
import { memoryKeyStore } from '../../crypto/keyStore';
import { consistencyHolds, headSignedBy, inclusionHolds, leafHash, type LogKey, type SignedHead } from '../../crypto/logProof';

interface Vectors {
  keyId: string;
  publicKey: string;
  publicKeyMlDsa: string;
  entries: { userId: number; entryHash: string }[];
  leafHashes: string[];
  heads: (SignedHead & { signedAt: number })[];
  inclusion: { leafIndex: number; treeSize: number; proof: string[] };
  consistency: { from: number; to: number; proof: string[] };
}

const vectors: Vectors = keyLogVectors;
const key: LogKey = { keyId: vectors.keyId, publicKey: vectors.publicKey, publicKeyMlDsa: vectors.publicKeyMlDsa, addedAt: '' };
const head = (index: number): SignedHead => ({ ...vectors.heads[index], signedAt: new Date(vectors.heads[index].signedAt).toISOString() });
const bytes = (values: string[]) => values.map(fromBase64);
const flip = (text: string) => toBase64(fromBase64(text).map((byte, index) => (index === 0 ? byte ^ 1 : byte)));

describe('the proofs the backend writes', () => {
  test('leaf hashes come out the same as the backend computes them', async () => {
    for (const [index, entry] of vectors.entries.entries()) {
      expect(toBase64(await leafHash(entry.userId, fromBase64(entry.entryHash)))).toBe(vectors.leafHashes[index]);
    }
  });

  test('an inclusion proof holds for its leaf and fails for another leaf, index or root', async () => {
    const { leafIndex, treeSize, proof } = vectors.inclusion;
    const root = fromBase64(vectors.heads[1].rootHash);
    const leaf = fromBase64(vectors.leafHashes[leafIndex]);

    expect(await inclusionHolds(leaf, leafIndex, treeSize, bytes(proof), root)).toBe(true);
    expect(await inclusionHolds(fromBase64(vectors.leafHashes[3]), leafIndex, treeSize, bytes(proof), root)).toBe(false);
    expect(await inclusionHolds(leaf, leafIndex + 1, treeSize, bytes(proof), root)).toBe(false);
    expect(await inclusionHolds(leaf, leafIndex, treeSize, bytes(proof), fromBase64(vectors.heads[0].rootHash))).toBe(false);
    expect(await inclusionHolds(leaf, leafIndex, treeSize, bytes([...proof, proof[0]]), root)).toBe(false);
    expect(await inclusionHolds(leaf, treeSize, treeSize, bytes(proof), root)).toBe(false);
    expect(await inclusionHolds(leaf, -1, treeSize, bytes(proof), root)).toBe(false);
  });

  test('a consistency proof ties the older root to the newer one and nothing else', async () => {
    const { from, to, proof } = vectors.consistency;
    const older = fromBase64(vectors.heads[0].rootHash);
    const newer = fromBase64(vectors.heads[1].rootHash);

    expect(await consistencyHolds(from, to, bytes(proof), older, newer)).toBe(true);
    expect(await consistencyHolds(from, to, bytes(proof), fromBase64(vectors.leafHashes[0]), newer)).toBe(false);
    expect(await consistencyHolds(from, to, bytes(proof), older, older)).toBe(false);
    expect(await consistencyHolds(from, to, bytes(proof.slice(1)), older, newer)).toBe(false);
    expect(await consistencyHolds(from, to, [], older, newer)).toBe(false);
    expect(await consistencyHolds(0, to, bytes(proof), older, newer)).toBe(false);
    expect(await consistencyHolds(to, from, bytes(proof), newer, older)).toBe(false);
    expect(await consistencyHolds(to, to, [], newer, newer)).toBe(true);
    expect(await consistencyHolds(to, to, bytes(proof), newer, newer)).toBe(false);
  });

  test('a head verifies with both signatures and fails when anything is altered', async () => {
    expect(await headSignedBy(head(0), key)).toBe(true);
    expect(await headSignedBy(head(1), key)).toBe(true);
    expect(await headSignedBy({ ...head(1), rootHash: flip(head(1).rootHash) }, key)).toBe(false);
    expect(await headSignedBy({ ...head(1), treeSize: 8 }, key)).toBe(false);
    expect(await headSignedBy({ ...head(1), signature: flip(head(1).signature) }, key)).toBe(false);
    expect(await headSignedBy({ ...head(1), signatureMlDsa: flip(head(1).signatureMlDsa) }, key)).toBe(false);
    expect(await headSignedBy({ ...head(1), signedAt: 'not a date' }, key)).toBe(false);
    expect(await headSignedBy({ ...head(1), keyId: 'ffffffffffffffff' }, key)).toBe(false);
    expect(await headSignedBy(head(1), { ...key, publicKeyMlDsa: flip(key.publicKeyMlDsa) })).toBe(false);
  });
});

describe('what a device does with a log head', () => {
  const entry = (overrides: Record<string, unknown> = {}) => ({
    userId: vectors.entries[4].userId,
    entry: {
      id: 5, change: 'DEVICE_ADDED' as const, subject: '', prevHash: null, entryHash: vectors.entries[4].entryHash,
      at: '', leafIndex: vectors.inclusion.leafIndex, inclusion: vectors.inclusion.proof, treeSize: vectors.inclusion.treeSize,
      ...overrides,
    },
  });
  const evidence = (overrides: Partial<LogEvidence> = {}): LogEvidence =>
    ({ head: head(1), keys: [key], consistency: { ...vectors.consistency }, entries: [entry()], ...overrides });
  const engine = () => createMessagingEngine(memoryKeyStore(), memoryArchive(), (work) => work());

  test('has nothing to check while the server has published no head', async () => {
    const device = engine();

    expect(await device.checkLog(evidence({ head: null }))).toBe('unchecked');
    expect(await device.logHeadSize()).toBe(0);
  });

  test('trusts the first head, then accepts a later one that extends it', async () => {
    const device = engine();

    expect(await device.checkLog(evidence({ head: head(0), consistency: null, entries: [] }))).toBe('ok');
    expect(await device.logHeadSize()).toBe(3);
    expect(await device.checkLog(evidence())).toBe('ok');
    expect(await device.logHeadSize()).toBe(7);
    expect(await device.checkLog(evidence({ consistency: null }))).toBe('ok');
  });

  test('waits instead of accusing when the proof it needs is missing', async () => {
    const device = engine();
    await device.checkLog(evidence({ head: head(0), consistency: null, entries: [] }));

    expect(await device.checkLog(evidence({ consistency: null }))).toBe('unchecked');
    expect(await device.logHeadSize()).toBe(3);
  });

  test('reports a fork once when the proof does not tie the heads together', async () => {
    const device = engine();
    await device.checkLog(evidence({ head: head(0), consistency: null, entries: [] }));
    const broken = evidence({ consistency: { ...vectors.consistency, proof: vectors.consistency.proof.slice(1) } });

    expect(await device.checkLog(broken)).toBe('forked');
    expect(await device.checkLog(broken)).toBe('known-fork');
    expect(await device.logHeadSize()).toBe(3);
  });

  test('reports a fork when a head is older than one already seen or differs at the same size', async () => {
    const device = engine();
    await device.checkLog(evidence());

    expect(await device.checkLog(evidence({ head: head(0), consistency: null, entries: [] }))).toBe('forked');
    const rewritten = { ...head(1), rootHash: head(0).rootHash };
    expect(await device.checkLog(evidence({ head: rewritten, entries: [] }))).toBe('forked');
  });

  test('reports a fork for a head signed by another key than the one it first saw', async () => {
    const device = engine();
    await device.checkLog(evidence({ head: head(0), consistency: null, entries: [] }));

    expect(await device.checkLog(evidence({ head: { ...head(1), keyId: 'ffffffffffffffff' } }))).toBe('forked');
    expect(await engine().checkLog(evidence({ keys: [] }))).toBe('forked');
    expect(await engine().checkLog(evidence({ head: { ...head(1), signature: flip(head(1).signature) } }))).toBe('forked');
  });

  test('reports a fork when an entry is not in the tree, and skips entries that are not under this head yet', async () => {
    expect(await engine().checkLog(evidence({ entries: [entry({ entryHash: flip(vectors.entries[4].entryHash) })] }))).toBe('forked');
    expect(await engine().checkLog(evidence({ entries: [entry({ leafIndex: null, inclusion: null, treeSize: null })] }))).toBe('ok');
    expect(await engine().checkLog(evidence({ entries: [entry({ entryHash: flip(vectors.entries[4].entryHash), treeSize: 3 })] }))).toBe('ok');
  });
});
