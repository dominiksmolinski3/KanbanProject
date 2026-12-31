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
    await cryptoApi.setPin({ wrappedPrivate: bytes(1), verifier: bytes(3), signature: bytes(2), signatureMlDsa: bytes(6) }, bytes(9));

    expect(sent(0)).toEqual({ path: '/api/crypto/identity/backup', method: 'PUT', body: { wrappedPrivate: 'AQ==', signature: 'Ag==', signatureMlDsa: 'Bg==' } });
    expect(sent(1)).toEqual({ path: '/api/crypto/pin', method: 'PUT', body: { wrappedPrivate: 'AQ==', verifier: 'Aw==', signature: 'Ag==', signatureMlDsa: 'Bg==', version: 'v2', salt: 'CQ==' } });
  });

  test('evaluates a blinded PIN and unlocks with the proof', async () => {
    (window.fetch as jest.Mock)
      .mockResolvedValueOnce(ok({ evaluated: 'Bw==', encapsulation: 'CA==' }))
      .mockResolvedValueOnce(ok({ evaluated: 'Bw==', encapsulation: null }));

    expect(await cryptoApi.evaluatePin({ blinded: bytes(4), kemPublic: bytes(6) }))
      .toEqual({ evaluated: bytes(7), encapsulation: bytes(8) });
    expect(await cryptoApi.evaluatePin({ blinded: bytes(4), kemPublic: null }, 'v1'))
      .toEqual({ evaluated: bytes(7), encapsulation: null });
    await cryptoApi.unlockWithPin(bytes(5));

    expect(sent(0)).toEqual({ path: '/api/crypto/pin/evaluate', method: 'POST', body: { blinded: 'BA==', kemPublic: 'Bg==', version: 'v2' } });
    expect(sent(1)).toEqual({ path: '/api/crypto/pin/evaluate', method: 'POST', body: { blinded: 'BA==', version: 'v1' } });
    expect(sent(2)).toEqual({ path: '/api/crypto/pin/unlock', method: 'POST', body: { proof: 'BQ==' } });
  });

  test('asks for an answer for a new PIN and gets the salt that belongs to it', async () => {
    (window.fetch as jest.Mock).mockResolvedValueOnce(ok({ evaluated: 'Bw==', encapsulation: 'CA==', salt: 'CQ==' }));

    expect(await cryptoApi.evaluateNewPin({ blinded: bytes(4), kemPublic: bytes(6) }))
      .toEqual({ evaluated: bytes(7), encapsulation: bytes(8), salt: bytes(9) });
    expect(sent(0)).toEqual({ path: '/api/crypto/pin/evaluate', method: 'POST', body: { blinded: 'BA==', kemPublic: 'Bg==', version: 'v2', newPin: true } });
  });

  test('registers a device with its session, signature and key packages', async () => {
    await cryptoApi.registerDevice(12, {
      signatureKey: bytes(1),
      credential: bytes(2),
      identitySignature: bytes(3),
      identitySignatureMlDsa: bytes(6),
      keyPackages: [{ ref: bytes(4), data: bytes(5), lastResort: true, suite: 16 }],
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
        keyPackages: [{ ref: 'BA==', data: 'BQ==', lastResort: true, suite: 16 }],
      },
    });
  });

  test('attaches, forgets and refills one device', async () => {
    await cryptoApi.attachSession(3, 20);
    await cryptoApi.forgetDevice(3);
    await cryptoApi.uploadKeyPackages(3, [{ ref: bytes(4), data: bytes(5), lastResort: false, suite: 1 }]);

    expect(sent(0)).toEqual({ path: '/api/crypto/devices/3/session', method: 'POST', body: { sessionId: 20 } });
    expect(sent(1)).toEqual({ path: '/api/crypto/devices/3', method: 'DELETE', body: undefined });
    expect(sent(2)).toEqual({
      path: '/api/crypto/devices/3/key-packages',
      method: 'POST',
      body: { keyPackages: [{ ref: 'BA==', data: 'BQ==', lastResort: false, suite: 1 }] },
    });
  });
  test('downloads the history backup with its version, and reads a missing one as none', async () => {
    window.fetch = jest.fn()
      .mockResolvedValueOnce({ ok: true, status: 200, headers: new Headers({ 'X-Backup-Version': '4' }),
        arrayBuffer: () => Promise.resolve(bytes(7, 8).buffer) })
      .mockResolvedValueOnce({ ok: false, status: 404,
        text: () => Promise.resolve(JSON.stringify({ code: 'HISTORY_BACKUP_NOT_FOUND', message: 'none' })) })
      .mockResolvedValueOnce({ ok: false, status: 404,
        text: () => Promise.resolve(JSON.stringify({ code: 'MESSAGING_UNAVAILABLE', message: 'off' })) });

    expect(await cryptoApi.historyBackup()).toEqual({ version: 4, bytes: bytes(7, 8) });
    expect(await cryptoApi.historyBackup()).toBeNull();
    await expect(cryptoApi.historyBackup()).rejects.toMatchObject({ code: 'MESSAGING_UNAVAILABLE' });
    expect(sent(0)).toEqual({ path: '/api/crypto/history-backup', method: 'GET', body: undefined });
  });

  test('saves the history backup as a file against a version, and deletes it', async () => {
    window.fetch = jest.fn().mockResolvedValue(ok({ version: 5, sizeBytes: 2, updatedAt: 'now' }));

    expect(await cryptoApi.saveHistoryBackup(4, bytes(1, 2))).toEqual({ version: 5, sizeBytes: 2, updatedAt: 'now' });
    await cryptoApi.deleteHistoryBackup();

    const [path, init] = (window.fetch as jest.Mock).mock.calls[0];
    expect(path).toBe('/api/crypto/history-backup');
    expect(init.method).toBe('PUT');
    expect(init.body.get('expectedVersion')).toBe('4');
    expect(init.body.get('file')).toBeInstanceOf(Blob);
    expect(sent(1)).toEqual({ path: '/api/crypto/history-backup', method: 'DELETE', body: undefined });
  });
});
