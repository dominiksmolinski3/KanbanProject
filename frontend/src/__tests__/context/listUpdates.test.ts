import { withMessage, withOwnDelivery, withOwnRead } from '../../context/messages/listUpdates';
import type { Conversation, ConversationMemberInfo } from '../../services/messagesApi';

const ME = 1;
const person = (userId: number, extra: Partial<ConversationMemberInfo> = {}): ConversationMemberInfo => ({
  userId, name: `Person ${userId}`, hasAvatar: false, role: 'MEMBER', state: 'ACTIVE', joinedAt: '2026-12-01T10:00:00Z',
  joinedSeq: 1, deliveredSeq: 3, readSeq: 3, ...extra,
});
const chat = (id: number, extra: Partial<Conversation> = {}): Conversation => ({
  id, kind: 'GROUP', boardId: null, boardName: null, groupId: 'AA==', epoch: 1, needsCommit: false,
  historyVisibility: 'JOINED', whoCanAdd: 'ADMINS', lastSeq: 3, createdAt: '2026-12-01T10:00:00Z',
  lastActivityAt: '2026-12-01T10:00:00Z', unread: 0, disappearAfter: null,
  me: { role: 'MEMBER', state: 'ACTIVE', joinedSeq: 1, deliveredSeq: 3, readSeq: 3, muted: false, pinned: false, archived: false },
  members: [person(ME), person(2)], ...extra,
});
const message = (seq: number, senderId = 2, conversationId = 7) =>
  ({ conversationId, seq, senderId, at: '2026-12-02T10:00:00Z' });

describe('a message announced for the list', () => {
  const list = [chat(5), chat(7, { unread: 1 })];

  test('from someone else is one more unread, on top, and moves its author\'s position', () => {
    const next = withMessage(list, message(4), ME)!;

    expect(next.map((each) => each.id)).toEqual([7, 5]);
    expect(next[0]).toMatchObject({ lastSeq: 4, unread: 2, lastActivityAt: '2026-12-02T10:00:00Z' });
    expect(next[0].me).toEqual(list[1].me);
    expect(next[0].members.map((each) => each.readSeq)).toEqual([3, 4]);
    expect(next[1]).toBe(list[0]);
  });

  test('of your own reads everything before it and accepts a request', () => {
    const asked = chat(7, { unread: 2 });
    asked.me = { ...asked.me, state: 'REQUEST', readSeq: 1, archived: true };

    const [next] = withMessage([asked], message(4, ME), ME)!;

    expect(next.unread).toBe(0);
    expect(next.me).toMatchObject({ state: 'ACTIVE', readSeq: 4, deliveredSeq: 4, archived: false });
  });

  test('leaves a chat you archived yourself in the archive', () => {
    const put = chat(7);
    put.me = { ...put.me, archived: true };

    expect(withMessage([put], message(4, ME), ME)![0].me.archived).toBe(true);
  });

  test('that the list already has changes nothing', () => {
    expect(withMessage(list, message(3), ME)).toBe(list);
    expect(withMessage(list, message(2, 99), ME)).toBe(list);
  });

  test('never sorts under an older one because this device\'s clock is behind', () => {
    const busy = chat(5, { lastActivityAt: '2026-12-02T11:00:00.123456Z' });

    expect(withMessage([busy, chat(7)], message(4), ME)![0].lastActivityAt).toBe('2026-12-02T11:00:00.123456Z');
  });

  test.each([
    ['a position was skipped', message(5)],
    ['the author is not a member here', message(4, 99)],
    ['the conversation is unknown', message(1, 2, 8)],
  ])('needs a reload when %s', (_reason, announced) => {
    expect(withMessage(list, announced, ME)).toBeNull();
  });
});

describe('your own positions', () => {
  const behind = chat(7, { lastSeq: 6, unread: 3 });

  test('delivery moves forward only, and leaves the unread count', () => {
    const [moved] = withOwnDelivery([behind], 7, 5)!;
    expect(moved.me.deliveredSeq).toBe(5);
    expect(moved.unread).toBe(3);
    expect(withOwnDelivery([moved], 7, 4)![0]).toBe(moved);
  });

  test('reading to the end clears the unread count', () => {
    expect(withOwnRead([behind], 7, 6)![0]).toMatchObject({ unread: 0, me: { readSeq: 6, deliveredSeq: 6 } });
  });

  test('reading part of it leaves a count only the server knows', () => {
    expect(withOwnRead([behind], 7, 5)).toBeNull();
    expect(withOwnRead([behind], 8, 1)).toBeNull();
  });

  test('a read that is already known changes nothing', () => {
    const list = [behind];
    expect(withOwnRead(list, 7, 3)).toBe(list);
  });
});
