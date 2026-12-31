/**
 * @jest-environment node
 */
import { sha256 } from '@noble/hashes/sha2.js';
import { ml_kem768_x25519 as xwing } from '@noble/post-quantum/hybrid.js';
import { toHex, utf8 } from '../../crypto/bytes';
import { HYBRID_SUITE } from '../../crypto/constants';
import { deriveSeed } from '../../crypto/hybridSuite';
import { ciphersuite } from '../../crypto/keys';

const fromHex = (hex: string) => Uint8Array.from(hex.match(/../g)!, (pair) => parseInt(pair, 16));

describe('the hybrid suite', () => {
  test('derives the key pair of the published HPKE test vector for KEM 0x647a', () => {
    const seed = deriveSeed(fromHex('c8575d137deab99ac98fb0873048c83c3a1f47ef5b409f609c0ca652f58c83e0'));

    expect(toHex(seed)).toBe('b6bfa0299b955e85224df2e468f29eeab377ff3b96d4462b39447a22d32b91be');
    expect(toHex(sha256(xwing.keygen(seed).publicKey)))
      .toBe('ad42b3d8669605eb351273b945e2f4bfe62986517b411e606c225d96d4de9099');
  });

  test('opens what it sealed, only with the same key, info and associated data', async () => {
    const { hpke, id } = await ciphersuite(HYBRID_SUITE);
    expect(id).toBe(HYBRID_SUITE);
    const [mine, other] = [await hpke.generateKeyPair(), await hpke.generateKeyPair()];
    const [info, aad] = [utf8('info'), utf8('aad')];
    const { ct, enc } = await hpke.seal(mine.publicKey, utf8('secret'), info, aad);

    expect(enc).toHaveLength(1120);
    expect(new TextDecoder().decode(await hpke.open(mine.privateKey, enc, ct, info, aad))).toBe('secret');
    await expect(hpke.open(other.privateKey, enc, ct, info, aad)).rejects.toThrow();
    await expect(hpke.open(mine.privateKey, enc, ct, info)).rejects.toThrow();
    await expect(hpke.open(mine.privateKey, enc, ct, utf8('other'), aad)).rejects.toThrow();
  });

  test('both sides export the same secret', async () => {
    const { hpke } = await ciphersuite(HYBRID_SUITE);
    const { publicKey, privateKey } = await hpke.deriveKeyPair(utf8('some input key material, 32 bytes'));
    const { enc, secret } = await hpke.exportSecret(publicKey, utf8('context'), 32, utf8('info'));

    expect(toHex(await hpke.importSecret(privateKey, utf8('context'), enc, 32, utf8('info')))).toBe(toHex(secret));
  });
});
