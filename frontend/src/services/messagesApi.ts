import { deleteChecked, getJson, patchJson, postJson, postVoid, putJson, queryString, read } from './http';
import { apiError } from './apiError';
import { SUITES } from '../crypto/constants';
import type { DirectoryMember, ServerMessage } from '../crypto/engine';
import type { KeyLogEntry } from '../crypto/keyLog';
import type { ConsistencyProof, LogKey, SignedHead } from '../crypto/logProof';

const API_BASE_URL = '/api';
const CONVERSATIONS = `${API_BASE_URL}/conversations`;

export type ConversationKind = 'DIRECT' | 'GROUP' | 'BOARD';
export type HistoryVisibility = 'JOINED' | 'DAYS_30' | 'ALL';
export type WhoCanAdd = 'ADMINS' | 'MEMBERS';
export type MemberRole = 'ADMIN' | 'MEMBER' | 'VIEWER';
export type MemberState = 'ACTIVE' | 'REQUEST';

export interface ConversationMemberInfo {
  userId: number;
  name: string;
  hasAvatar: boolean;
  role: MemberRole;
  state: MemberState;
  joinedAt: string;
  joinedSeq: number;
  deliveredSeq: number;
  readSeq: number;
}

export interface Membership {
  role: MemberRole;
  state: MemberState;
  joinedSeq: number;
  deliveredSeq: number;
  readSeq: number;
  muted: boolean;
  pinned: boolean;
  archived: boolean;
}

export interface Conversation {
  id: number;
  kind: ConversationKind;
  boardId: number | null;
  boardName: string | null;
  groupId: string;
  epoch: number;
  suite?: number;
  needsCommit: boolean;
  historyVisibility: HistoryVisibility;
  whoCanAdd: WhoCanAdd;
  lastSeq: number;
  createdAt: string;
  lastActivityAt: string;
  unread: number;
  disappearAfter: number | null;
  me: Membership;
  members: ConversationMemberInfo[];
}

export interface Contact {
  id: number;
  name: string;
  email: string | null;
  hasAvatar: boolean;
  messaging: boolean;
}

export interface BlockedPerson {
  userId: number;
  name: string;
  createdAt: string;
}

export interface Posted {
  seq: number;
  epoch: number;
  createdAt: string;
}

export interface UploadedBlob {
  id: number;
  size: number;
}

export interface Welcome {
  id: number;
  conversationId: number;
  seq: number;
  body: string;
}

export interface ClaimedKeyPackage {
  deviceId: number;
  userId: number;
  keyPackage: string;
}

export interface ConversationSettings {
  muted?: boolean;
  pinned?: boolean;
  archived?: boolean;
  historyVisibility?: HistoryVisibility;
  whoCanAdd?: WhoCanAdd;
  disappearAfter?: number;
}

export interface NewConversation {
  kind: ConversationKind;
  userIds: number[];
  historyVisibility?: HistoryVisibility;
  whoCanAdd?: WhoCanAdd;
}

export const MESSAGE_PAGE = 100;

const conversation = (id: number) => `${CONVERSATIONS}/${id}`;

export const messagesApi = {
  list: () => getJson<Conversation[]>(CONVERSATIONS),

  get: (id: number) => getJson<Conversation>(conversation(id)),

  create: (request: NewConversation) => postJson<Conversation>(CONVERSATIONS, request),

  contacts: () => getJson<Contact[]>(`${CONVERSATIONS}/contacts`),

  lookup: (email: string) => postJson<Contact>(`${CONVERSATIONS}/lookup`, { email }),

  update: (id: number, settings: ConversationSettings) => patchJson<Conversation>(conversation(id), settings),

  addMembers: (id: number, userIds: number[]) =>
    postJson<Conversation>(`${CONVERSATIONS}/${id}/members`, { userIds }),

  setRole: (id: number, userId: number, role: MemberRole) =>
    putJson<Conversation>(`${CONVERSATIONS}/${id}/members/${userId}`, { role }),

  removeMember: (id: number, userId: number) => deleteChecked(`${CONVERSATIONS}/${id}/members/${userId}`),

  accept: (id: number) => postJson<Conversation>(`${CONVERSATIONS}/${id}/accept`),

  markDelivered: (id: number, seq: number) => postVoid(`${CONVERSATIONS}/${id}/delivered`, { seq }),

  markRead: (id: number, seq: number) => postVoid(`${CONVERSATIONS}/${id}/read`, { seq }),

  typing: (id: number) => postVoid(`${CONVERSATIONS}/${id}/typing`),

  directory: (id: number) => getJson<DirectoryMember[]>(`${CONVERSATIONS}/${id}/devices`),

  claim: (id: number, deviceIds: number[], suite: number) =>
    postJson<ClaimedKeyPackage[]>(`${CONVERSATIONS}/${id}/key-packages`, { deviceIds, suite }),

  commit: (id: number, body: { deviceId: number; epoch: number; body: string; welcome: string | null;
    welcomeDeviceIds: number[]; suite: number; replaces?: { epoch: number; groupId: string } }) => postJson<Posted>(`${CONVERSATIONS}/${id}/commits`, body),

  post: (id: number, body: { deviceId: number; epoch: number; body: string; suite: number }) =>
    postJson<Posted>(`${CONVERSATIONS}/${id}/messages`, body),

  messages: (id: number, after: number, size = MESSAGE_PAGE) =>
    getJson<ServerMessage[]>(`${CONVERSATIONS}/${id}/messages?${queryString({ after, size })}`),

  welcomes: (deviceId: number) =>
    getJson<Welcome[]>(`${API_BASE_URL}/crypto/devices/${deviceId}/welcomes?${queryString({ suites: SUITES.join() })}`),

  dropWelcome: (deviceId: number, welcomeId: number, rejected = false) =>
    deleteChecked(`${API_BASE_URL}/crypto/devices/${deviceId}/welcomes/${welcomeId}?rejected=${rejected}`),

  keyLog: (userId: number, after: number) =>
    getJson<KeyLogEntry[]>(`${API_BASE_URL}/crypto/users/${userId}/key-log?${queryString({ after })}`),

  logHead: (): Promise<SignedHead | null> =>
    getJson<SignedHead>(`${API_BASE_URL}/crypto/log/head`).catch((error: { status?: number }) => {
      if (error?.status === 404) return null;
      throw error;
    }),

  logKeys: () => getJson<LogKey[]>(`${API_BASE_URL}/crypto/log/keys`),

  logConsistency: (from: number, to: number) =>
    getJson<ConsistencyProof>(`${API_BASE_URL}/crypto/log/consistency?${queryString({ from, to })}`),

  uploadBlob: async (id: number, bytes: Uint8Array) => {
    const form = new FormData();
    form.append('file', new Blob([bytes as BlobPart]), 'attachment');
    return read<UploadedBlob>(await fetch(`${CONVERSATIONS}/${id}/blobs`, { method: 'POST', body: form }));
  },

  downloadBlob: async (id: number, blobId: number) => {
    const response = await fetch(`${CONVERSATIONS}/${id}/blobs/${blobId}`);
    if (!response.ok) throw await apiError(response);
    return new Uint8Array(await response.arrayBuffer());
  },

  blocks: () => getJson<BlockedPerson[]>(`${API_BASE_URL}/blocks`),

  block: (userId: number) => postVoid(`${API_BASE_URL}/blocks`, { userId }),

  unblock: (userId: number) => deleteChecked(`${API_BASE_URL}/blocks/${userId}`),
};
