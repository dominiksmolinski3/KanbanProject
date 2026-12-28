import type { Conversation } from '../../services/messagesApi';

export interface AnnouncedMessage {
  conversationId: number;
  seq: number;
  senderId: number;
  at: string;
}

// Null means the cached list cannot tell, and has to be loaded again.
type Updated = Conversation[] | null;

const later = (a: string, b: string) => (Date.parse(b) > Date.parse(a) ? b : a);

export function withMessage(list: Conversation[], message: AnnouncedMessage, userId: number): Updated {
  const { conversationId, seq, senderId, at } = message;
  const known = list.find((each) => each.id === conversationId);
  if (!known) return null;
  if (seq <= known.lastSeq) return list;
  if (seq > known.lastSeq + 1 || !known.members.some((member) => member.userId === senderId)) return null;

  const mine = senderId === userId;
  // Writing accepts a request and reads everything before it, on the server as here.
  const position = { state: 'ACTIVE', deliveredSeq: seq, readSeq: seq } as const;
  const next: Conversation = {
    ...known,
    lastSeq: seq,
    lastActivityAt: list.reduce((newest, each) => later(newest, each.lastActivityAt), at),
    unread: mine ? 0 : known.unread + 1,
    me: mine ? { ...known.me, ...position, archived: known.me.archived && known.me.state !== 'REQUEST' } : known.me,
    members: known.members.map((member) => (member.userId === senderId ? { ...member, ...position } : member)),
  };
  return [next, ...list.filter((each) => each !== known)];
}

export function withOwnDelivery(list: Conversation[], conversationId: number, seq: number): Updated {
  return list.map((each) => (each.id === conversationId && seq > each.me.deliveredSeq
    ? { ...each, me: { ...each.me, deliveredSeq: seq } } : each));
}

export function withOwnRead(list: Conversation[], conversationId: number, seq: number): Updated {
  const known = list.find((each) => each.id === conversationId);
  if (!known) return null;
  if (seq <= known.me.readSeq) return list;
  if (seq !== known.lastSeq) return null;
  return list.map((each) => (each === known
    ? { ...each, unread: 0, me: { ...each.me, readSeq: seq, deliveredSeq: seq } } : each));
}
