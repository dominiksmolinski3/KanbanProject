import {
  clientStateDecoder,
  clientStateEncoder,
  createApplicationMessage,
  createCommit,
  createGroup,
  decode,
  decodeClientStateV1,
  defaultKeyPackageEqualityConfig,
  defaultKeyRetentionConfig,
  defaultLifetimeConfig,
  defaultPaddingConfig,
  isDefaultCredential,
  defaultCredentialTypes,
  defaultExtensionTypes,
  defaultProposalTypes,
  encode,
  generateKeyPackageWithKey,
  joinGroup,
  makeCustomExtension,
  mlsMessageDecoder,
  mlsMessageEncoder,
  nodeTypes,
  processMessage,
  wireformats,
  zeroOutUint8Array,
  type AuthenticationService,
  type ClientState,
  type ClientConfig,
  type Credential,
  type CustomExtension,
  type GroupContextExtension,
  type KeyPackage,
  type MlsContext,
  type MlsMessage,
  type PrivateKeyPackage,
  type Proposal,
} from 'ts-mls';
import { CLASSIC_SUITE } from './constants';
import { ciphersuite, GROUP_NAME_EXTENSION, messagingCapabilities } from './keys';

export { GROUP_NAME_EXTENSION };

const OWN_PACKAGE_LIFETIME_SECONDS = 24 * 60 * 60;

export interface GroupSigner {
  signKey: Uint8Array;
  signatureKey: Uint8Array;
  credential: Uint8Array;
}

export interface RosterLeaf {
  leafIndex: number;
  credential: Uint8Array;
  signatureKey: Uint8Array;
}

export type CredentialCheck = (credential: Uint8Array, signatureKey: Uint8Array) => boolean;

export interface PreparedCommit {
  state: ClientState;
  commit: Uint8Array;
  welcome: Uint8Array | null;
}

export class MlsFormatError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'MlsFormatError';
  }
}

const clientConfig: ClientConfig = {
  keyRetentionConfig: defaultKeyRetentionConfig,
  lifetimeConfig: defaultLifetimeConfig,
  keyPackageEqualityConfig: defaultKeyPackageEqualityConfig,
  paddingConfig: defaultPaddingConfig,
};

export const basicIdentity = (credential: Credential): Uint8Array | null =>
  isDefaultCredential(credential) && credential.credentialType === defaultCredentialTypes.basic
    ? credential.identity
    : null;

const authService = (check: CredentialCheck): AuthenticationService => ({
  batchSize: 100,
  validateCredentialBatch: async (batches) => {
    const valid = batches.every((batch) => batch.every(({ credential, signaturePublicKey }) => {
      const identity = basicIdentity(credential);
      return identity !== null && check(identity, signaturePublicKey);
    }));
    return valid ? { kind: 'ok' } : { kind: 'error', error: 'Credential is not in the directory' };
  },
});

const mlsContext = async (check: CredentialCheck, suite: number): Promise<MlsContext> => ({
  cipherSuite: await ciphersuite(suite),
  authService: authService(check),
  clientConfig,
});

const nameExtension = (name: string): CustomExtension =>
  makeCustomExtension({ extensionType: GROUP_NAME_EXTENSION, extensionData: new TextEncoder().encode(name) });

const REQUIRED_CAPABILITIES: GroupContextExtension = {
  extensionType: defaultExtensionTypes.required_capabilities,
  extensionData: { extensionTypes: [GROUP_NAME_EXTENSION], proposalTypes: [], credentialTypes: [] },
};

const isNameExtension = (extension: GroupContextExtension) => extension.extensionType === GROUP_NAME_EXTENSION;

const encodeMessage = (message: MlsMessage): Uint8Array => encode(mlsMessageEncoder, message);

const consume = (keys: Uint8Array[]) => keys.forEach(zeroOutUint8Array);

export function groupName(state: ClientState): string | null {
  const extension = state.groupContext.extensions.find(isNameExtension);
  return extension ? new TextDecoder().decode(extension.extensionData as Uint8Array) : null;
}

export const groupSuite = (state: ClientState): number => state.groupContext.cipherSuite;

export const groupEpoch = (state: ClientState): number => Number(state.groupContext.epoch);

export function roster(state: ClientState): RosterLeaf[] {
  const leaves: RosterLeaf[] = [];
  state.ratchetTree.forEach((node, index) => {
    const identity = index % 2 === 0 && node?.nodeType === nodeTypes.leaf ? basicIdentity(node.leaf.credential) : null;
    if (node?.nodeType === nodeTypes.leaf && identity) {
      leaves.push({
        leafIndex: index / 2,
        credential: identity,
        signatureKey: node.leaf.signaturePublicKey,
      });
    }
  });
  return leaves;
}

export function decodeKeyPackage(data: Uint8Array): KeyPackage {
  const decoded = decode(mlsMessageDecoder, data);
  if (decoded?.wireformat !== wireformats.mls_key_package) {
    throw new MlsFormatError('Not a key package');
  }
  return decoded.keyPackage;
}

async function ownKeyPackage(signer: GroupSigner, suite: number): Promise<{ publicPackage: KeyPackage; privatePackage: PrivateKeyPackage }> {
  const seconds = Math.floor(Date.now() / 1000);
  return generateKeyPackageWithKey({
    credential: { credentialType: defaultCredentialTypes.basic, identity: signer.credential },
    capabilities: messagingCapabilities(),
    lifetime: { notBefore: BigInt(seconds - 3600), notAfter: BigInt(seconds + OWN_PACKAGE_LIFETIME_SECONDS) },
    signatureKeyPair: { signKey: signer.signKey, publicKey: signer.signatureKey },
    cipherSuite: await ciphersuite(suite),
  });
}

export async function foundGroup(groupId: Uint8Array, signer: GroupSigner, name: string | null,
  check: CredentialCheck, suite = CLASSIC_SUITE): Promise<ClientState> {
  const own = await ownKeyPackage(signer, suite);
  return createGroup({
    context: await mlsContext(check, suite),
    groupId,
    keyPackage: own.publicPackage,
    privateKeyPackage: own.privatePackage,
    extensions: [REQUIRED_CAPABILITIES, ...(name ? [nameExtension(name)] : [])],
  });
}

export interface Changes {
  add?: KeyPackage[];
  remove?: number[];
  name?: string;
}

export async function commitChanges(state: ClientState, changes: Changes, check: CredentialCheck): Promise<PreparedCommit> {
  const proposals: Proposal[] = [
    ...(changes.remove ?? []).map((removed): Proposal => ({ proposalType: defaultProposalTypes.remove, remove: { removed } })),
    ...(changes.add ?? []).map((keyPackage): Proposal => ({ proposalType: defaultProposalTypes.add, add: { keyPackage } })),
  ];
  if (changes.name !== undefined) {
    proposals.push({
      proposalType: defaultProposalTypes.group_context_extensions,
      groupContextExtensions: {
        extensions: [...state.groupContext.extensions.filter((extension) => !isNameExtension(extension)),
          nameExtension(changes.name)],
      },
    });
  }
  const result = await createCommit({
    context: await mlsContext(check, groupSuite(state)), state, extraProposals: proposals, ratchetTreeExtension: true,
  });
  consume(result.consumed);
  return {
    state: result.newState,
    commit: encodeMessage(result.commit),
    welcome: result.welcome
      ? encodeMessage(result.welcome)
      : null,
  };
}

export async function joinFromWelcome(welcome: Uint8Array, keyPackage: KeyPackage, privatePackage: PrivateKeyPackage,
  check: CredentialCheck): Promise<ClientState> {
  const decoded = decode(mlsMessageDecoder, welcome);
  if (decoded?.wireformat !== wireformats.mls_welcome) {
    throw new MlsFormatError('Not a welcome');
  }
  return joinGroup({
    context: await mlsContext(check, decoded.welcome.cipherSuite), welcome: decoded.welcome, keyPackage, privateKeys: privatePackage,
  });
}

export function messageGroupId(body: Uint8Array): Uint8Array | null {
  const decoded = decode(mlsMessageDecoder, body);
  if (decoded?.wireformat === wireformats.mls_private_message) return decoded.privateMessage.groupId;
  if (decoded?.wireformat === wireformats.mls_public_message) return decoded.publicMessage.content.groupId;
  return null;
}

export type Received =
  | { kind: 'commit'; state: ClientState }
  | { kind: 'application'; state: ClientState; plaintext: Uint8Array };

export async function receive(state: ClientState, body: Uint8Array, check: CredentialCheck): Promise<Received> {
  const decoded = decode(mlsMessageDecoder, body);
  if (decoded?.wireformat !== wireformats.mls_private_message && decoded?.wireformat !== wireformats.mls_public_message) {
    throw new MlsFormatError('Not a group message');
  }
  const result = await processMessage({
    context: await mlsContext(check, groupSuite(state)), state, message: decoded, callback: () => 'accept',
  });
  consume(result.consumed);
  if (result.kind === 'applicationMessage') {
    return { kind: 'application', state: result.newState, plaintext: result.message };
  }
  return { kind: 'commit', state: result.newState };
}

export async function encrypt(state: ClientState, plaintext: Uint8Array, check: CredentialCheck):
  Promise<{ state: ClientState; body: Uint8Array }> {
  const result = await createApplicationMessage({ context: await mlsContext(check, groupSuite(state)), state, message: plaintext });
  consume(result.consumed);
  return { state: result.newState, body: encodeMessage(result.message) };
}

const STATE_MAGIC = new TextEncoder().encode('KMLS2');

const hasStateMagic = (bytes: Uint8Array) => STATE_MAGIC.every((byte, i) => bytes[i] === byte);

export const encodeState = (state: ClientState): Uint8Array => {
  const encoded = encode(clientStateEncoder, state);
  const out = new Uint8Array(STATE_MAGIC.length + encoded.length);
  out.set(STATE_MAGIC);
  out.set(encoded, STATE_MAGIC.length);
  return out;
};

export async function decodeState(bytes: Uint8Array): Promise<ClientState> {
  const decoded = hasStateMagic(bytes)
    ? decode(clientStateDecoder, bytes.subarray(STATE_MAGIC.length))
    : await decodeClientStateV1({ encodedState: bytes, cipherSuite: await ciphersuite() });
  if (!decoded) {
    throw new MlsFormatError('Unreadable group state');
  }
  return decoded;
}
