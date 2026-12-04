import { cryptoApi } from '../../services/cryptoApi';

const ok = (body: unknown) => ({ ok: true, status: 200, json: () => Promise.resolve(body) });

const sent = (call: number) => {
  const [path, init] = (window.fetch as jest.Mock).mock.calls[call];
  return { path, method: init?.method ?? 'GET', body: init?.body ? JSON.parse(init.body) : undefined };
};

const bytes = (...values: number[]) => new Uint8Array(values);

describe('cryptoApi', () => {
  beforeEach(() => {
    window.fetch = jest.fn().mockResolvedValue(ok({}));
  });

  test('reads the status and the recovery-key backup', async () => {
    await cryptoApi.status();
    await cryptoApi.identityBackup();

    expect(sent(0)).toEqual({ path: '/api/crypto/status', method: 'GET', body: undefined });
    expect(sent(1)).toEqual({ path: '/api/crypto/identity/backup', method: 'GET', body: undefined });
  });

  test('creates or replaces the identity as base64, with both keys and their binding, with or without a recovery-key wrap', async () => {
    const identity = { publicKey: bytes(1, 2, 3), publicKeyMlDsa: bytes(4), bindingSignature: bytes(5), bindingSignatureMlDsa: bytes(6) };
    const keys = { publicKey: 'AQID', publicKeyMlDsa: 'BA==', bindingSignature: 'BQ==', bindingSignatureMlDsa: 'Bg==' };
    await cryptoApi.createIdentity(identity, bytes(255));
    await cryptoApi.replaceIdentity(identity, null);

    expect(sent(0)).toEqual({ path: '/api/crypto/identity', method: 'POST', body: { ...keys, wrappedPrivate: '/w==' } });
    expect(sent(1)).toEqual({ path: '/api/crypto/identity', method: 'PUT', body: { ...keys, wrappedPrivate: null } });
  });

  test('upgrades the identity with the ML-DSA key, its binding and a signature for each device', async () => {
    await cryptoApi.upgradeIdentity({
      publicKeyMlDsa: bytes(1),
      bindingSignature: bytes(2),
      bindingSignatureMlDsa: bytes(3),
      devices: [{ id: 41, identitySignatureMlDsa: bytes(4) }],
    });

    expect(sent(0)).toEqual({
      path: '/api/crypto/identity/ml-dsa',
      method: 'PUT',
      body: { publicKeyMlDsa: 'AQ==', bindingSignature: 'Ag==', bindingSignatureMlDsa: 'Aw==', devices: [{ id: 41, identitySignatureMlDsa: 'BA==' }] },
    });
  });

  test('adds a recovery key and sets a PIN with their signatures', async () => {
    await cryptoApi.setRecoveryKey({ wrappedPrivate: bytes(1), signature: bytes(2), signatureMlDsa: bytes(6) });
    await cryptoApi.setPin({ wrappedPrivate: bytes(1), verifier: bytes(3), signature: bytes(2), signatureMlDsa: bytes(6) });

    expect(sent(0)).toEqual({ path: '/api/crypto/identity/backup', method: 'PUT', body: { wrappedPrivate: 'AQ==', signature: 'Ag==', signatureMlDsa: 'Bg==' } });
    expect(sent(1)).toEqual({ path: '/api/crypto/pin', method: 'PUT', body: { wrappedPrivate: 'AQ==', verifier: 'Aw==', signature: 'Ag==', signatureMlDsa: 'Bg==', version: 'v1' } });
  });

  test('evaluates a blinded PIN and unlocks with the proof', async () => {
    await cryptoApi.evaluatePin(bytes(4));
    await cryptoApi.unlockWithPin(bytes(5));

    expect(sent(0)).toEqual({ path: '/api/crypto/pin/evaluate', method: 'POST', body: { blinded: 'BA==', version: 'v1' } });
    expect(sent(1)).toEqual({ path: '/api/crypto/pin/unlock', method: 'POST', body: { proof: 'BQ==' } });
  });

  test('registers a device with its session, signature and key packages', async () => {
    await cryptoApi.registerDevice(12, {
      signatureKey: bytes(1),
      credential: bytes(2),
      identitySignature: bytes(3),
      identitySignatureMlDsa: bytes(6),
      keyPackages: [{ ref: bytes(4), data: bytes(5), lastResort: true }],
    });

    expect(sent(0)).toEqual({
      path: '/api/crypto/devices',
      method: 'POST',
      body: {
        sessionId: 12,
        signatureKey: 'AQ==',
        credential: 'Ag==',
        identitySignature: 'Aw==',
        identitySignatureMlDsa: 'Bg==',
        keyPackages: [{ ref: 'BA==', data: 'BQ==', lastResort: true }],
      },
    });
  });

  test('attaches, forgets and refills one device', async () => {
    await cryptoApi.attachSession(3, 20);
    await cryptoApi.forgetDevice(3);
    await cryptoApi.uploadKeyPackages(3, [{ ref: bytes(4), data: bytes(5), lastResort: false }]);

    expect(sent(0)).toEqual({ path: '/api/crypto/devices/3/session', method: 'POST', body: { sessionId: 20 } });
    expect(sent(1)).toEqual({ path: '/api/crypto/devices/3', method: 'DELETE', body: undefined });
    expect(sent(2)).toEqual({
      path: '/api/crypto/devices/3/key-packages',
      method: 'POST',
      body: { keyPackages: [{ ref: 'BA==', data: 'BQ==', lastResort: false }] },
    });
  });
});
