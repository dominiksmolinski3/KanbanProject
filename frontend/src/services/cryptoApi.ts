import { apiError } from './apiError';
import { deleteChecked, getJson, postJson, postVoid, putJson, read } from './http';
import { fromBase64, toBase64 } from '../crypto/bytes';
import { PIN_EVALUATOR_VERSION, type PinVersion } from '../crypto/constants';
import type { KeyPackageUpload } from '../crypto/keys';
import type { PinAnswer, PinQuestion } from '../crypto/pin';
import type { CreatedIdentity, IdentityUpgrade, PinWrap, PreparedDevice, SignedWrap } from '../crypto/deviceVault';

const API_BASE_URL = '/api';
const PIN_EVALUATE = `${API_BASE_URL}/crypto/pin/evaluate`;
const HISTORY_BACKUP = `${API_BASE_URL}/crypto/history-backup`;

export interface SuiteKeyPackages {
  suite: number;
  keyPackages: number;
  lastResort: boolean;
}

export interface MessagingDevice {
  id: number;
  sessionId: number | null;
  signatureKey: string;
  label: string | null;
  createdAt: string;
  lastSeenAt: string;
  keyPackages: number;
  credential?: string | null;
  suites?: SuiteKeyPackages[];
}

export interface MessagingIdentity {
  publicKey: string;
  createdAt: string;
  recoveryKey: boolean;
  keyType?: 'ed25519' | 'hybrid';
  publicKeyMlDsa?: string | null;
}

export interface PinStatus {
  available: boolean;
  set: boolean;
  attemptsLeft: number;
  version?: PinVersion;
  resetRequired?: boolean;
}

interface PinEvaluation {
  evaluated: string;
  encapsulation?: string | null;
}

/** The salt belongs to the answer: the server needs it back when the PIN is stored. */
export interface NewPinAnswer extends PinAnswer {
  salt: Uint8Array;
}

export interface HistoryBackupStatus {
  version: number;
  sizeBytes: number;
  updatedAt: string;
}

export interface SavedHistoryBackup {
  version: number;
  bytes: Uint8Array;
}

export interface MessagingStatus {
  enabled: boolean;
  identity: MessagingIdentity | null;
  pin: PinStatus | null;
  devices: MessagingDevice[];
  historyBackup?: HistoryBackupStatus | null;
}

export interface DeviceLink {
  id: string;
  devicePublic: string;
  linkerPublic: string | null;
  sealed: string | null;
  expiresAt: string;
}

export interface IdentityBackup {
  publicKey: string;
  wrappedPrivate: string;
}

const packageBody = (packages: KeyPackageUpload[]) => packages.map((keyPackage) => ({
  ref: toBase64(keyPackage.ref),
  data: toBase64(keyPackage.data),
  lastResort: keyPackage.lastResort,
  suite: keyPackage.suite,
}));

const identityBody = (identity: CreatedIdentity, recoveryWrap: Uint8Array | null) => ({
  publicKey: toBase64(identity.publicKey),
  wrappedPrivate: recoveryWrap ? toBase64(recoveryWrap) : null,
  publicKeyMlDsa: toBase64(identity.publicKeyMlDsa),
  bindingSignature: toBase64(identity.bindingSignature),
  bindingSignatureMlDsa: toBase64(identity.bindingSignatureMlDsa),
});

const questionBody = (question: PinQuestion, version: PinVersion) => ({
  blinded: toBase64(question.blinded),
  version,
  ...(question.kemPublic && { kemPublic: toBase64(question.kemPublic) }),
});

const pinAnswer = (evaluation: PinEvaluation): PinAnswer => ({
  evaluated: fromBase64(evaluation.evaluated),
  encapsulation: evaluation.encapsulation ? fromBase64(evaluation.encapsulation) : null,
});

export const cryptoApi = {
  status: () => getJson<MessagingStatus>(`${API_BASE_URL}/crypto/status`),

  createIdentity: (identity: CreatedIdentity, recoveryWrap: Uint8Array | null) =>
    postJson<MessagingIdentity>(`${API_BASE_URL}/crypto/identity`, identityBody(identity, recoveryWrap)),

  replaceIdentity: (identity: CreatedIdentity, recoveryWrap: Uint8Array | null) =>
    putJson<MessagingIdentity>(`${API_BASE_URL}/crypto/identity`, identityBody(identity, recoveryWrap)),

  upgradeIdentity: (upgrade: IdentityUpgrade) =>
    putJson<MessagingIdentity>(`${API_BASE_URL}/crypto/identity/ml-dsa`, {
      publicKeyMlDsa: toBase64(upgrade.publicKeyMlDsa),
      bindingSignature: toBase64(upgrade.bindingSignature),
      bindingSignatureMlDsa: toBase64(upgrade.bindingSignatureMlDsa),
      devices: upgrade.devices.map((device) => ({
        id: device.id,
        identitySignatureMlDsa: toBase64(device.identitySignatureMlDsa),
      })),
    }),

  identityBackup: () => getJson<IdentityBackup>(`${API_BASE_URL}/crypto/identity/backup`),

  setRecoveryKey: (wrap: SignedWrap) =>
    putJson<MessagingIdentity>(`${API_BASE_URL}/crypto/identity/backup`, {
      wrappedPrivate: toBase64(wrap.wrappedPrivate),
      signature: toBase64(wrap.signature),
      signatureMlDsa: toBase64(wrap.signatureMlDsa),
    }),

  evaluatePin: async (question: PinQuestion, version: PinVersion = PIN_EVALUATOR_VERSION): Promise<PinAnswer> =>
    pinAnswer(await postJson<PinEvaluation>(PIN_EVALUATE, questionBody(question, version))),

  evaluateNewPin: async (question: PinQuestion): Promise<NewPinAnswer> => {
    const evaluation = await postJson<PinEvaluation & { salt: string }>(PIN_EVALUATE,
      { ...questionBody(question, PIN_EVALUATOR_VERSION), newPin: true });
    return { ...pinAnswer(evaluation), salt: fromBase64(evaluation.salt) };
  },

  setPin: (wrap: PinWrap, salt: Uint8Array) =>
    putJson<PinStatus>(`${API_BASE_URL}/crypto/pin`, {
      wrappedPrivate: toBase64(wrap.wrappedPrivate),
      verifier: toBase64(wrap.verifier),
      signature: toBase64(wrap.signature),
      signatureMlDsa: toBase64(wrap.signatureMlDsa),
      version: PIN_EVALUATOR_VERSION,
      salt: toBase64(salt),
    }),

  unlockWithPin: (proof: Uint8Array) =>
    postJson<IdentityBackup>(`${API_BASE_URL}/crypto/pin/unlock`, { proof: toBase64(proof) }),

  registerDevice: (sessionId: number, device: PreparedDevice) =>
    postJson<MessagingDevice>(`${API_BASE_URL}/crypto/devices`, {
      sessionId,
      signatureKey: toBase64(device.signatureKey),
      credential: toBase64(device.credential),
      identitySignature: toBase64(device.identitySignature),
      identitySignatureMlDsa: toBase64(device.identitySignatureMlDsa),
      keyPackages: packageBody(device.keyPackages),
    }),

  createLink: (devicePublic: Uint8Array) =>
    postJson<DeviceLink>(`${API_BASE_URL}/crypto/links`, { devicePublic: toBase64(devicePublic) }),

  getLink: (id: string) => getJson<DeviceLink>(`${API_BASE_URL}/crypto/links/${id}`),

  answerLink: (id: string, linkerPublic: Uint8Array, sealed: Uint8Array) =>
    postVoid(`${API_BASE_URL}/crypto/links/${id}/answer`,
      { linkerPublic: toBase64(linkerPublic), sealed: toBase64(sealed) }),

  cancelLink: (id: string) => deleteChecked(`${API_BASE_URL}/crypto/links/${id}`),

  attachSession: (deviceId: number, sessionId: number) =>
    postJson<MessagingDevice>(`${API_BASE_URL}/crypto/devices/${deviceId}/session`, { sessionId }),

  forgetDevice: (deviceId: number) => deleteChecked(`${API_BASE_URL}/crypto/devices/${deviceId}`),

  historyBackup: async (): Promise<SavedHistoryBackup | null> => {
    const response = await fetch(HISTORY_BACKUP);
    if (!response.ok) {
      const error = await apiError(response);
      if (error.code === 'HISTORY_BACKUP_NOT_FOUND') return null;
      throw error;
    }
    return {
      version: Number(response.headers.get('X-Backup-Version')),
      bytes: new Uint8Array(await response.arrayBuffer()),
    };
  },

  saveHistoryBackup: async (expectedVersion: number, bytes: Uint8Array) => {
    const form = new FormData();
    form.append('expectedVersion', String(expectedVersion));
    form.append('file', new Blob([bytes as BlobPart]), 'history-backup');
    return read<HistoryBackupStatus>(await fetch(HISTORY_BACKUP, { method: 'PUT', body: form }));
  },

  deleteHistoryBackup: () => deleteChecked(HISTORY_BACKUP),

  uploadKeyPackages: (deviceId: number, packages: KeyPackageUpload[]) =>
    postJson<{ available: number }>(`${API_BASE_URL}/crypto/devices/${deviceId}/key-packages`, {
      keyPackages: packageBody(packages),
    }),
};
