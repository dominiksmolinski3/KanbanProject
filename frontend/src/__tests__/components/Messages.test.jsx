import { act, fireEvent, render, screen, waitFor, within } from '../../test-utils/rtl';
import '@testing-library/jest-dom';
import { MemoryRouter, useLocation } from 'react-router-dom';
import Messages from '../../components/Messages';
import { LIST_MAX_AGE_MS, MessagesProvider, TRUST_CHECK_MS, useUnreadMessages } from '../../context/MessagesContext';
import { messagesApi } from '../../services/messagesApi';
import { watchConversations } from '../../services/conversationEvents';
import { useMessagingState } from '../../components/devices/useMessagingKeys';
import ConversationList from '../../components/messages/ConversationList';
import Thread from '../../components/messages/Thread';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key, options) => (options && (options.name ?? options.count ?? options.emoji) !== undefined
      ? `${key}:${options.name ?? options.count ?? options.emoji}` : key),
    i18n: { language: 'en' },
  }),
}));

jest.mock('../../context/AuthContext', () => ({ useAuth: () => ({ user: { id: 1 } }) }));
jest.mock('../../components/devices/useMessagingKeys', () => ({ useMessagingState: jest.fn() }));
jest.mock('../../services/conversationEvents', () => ({ watchConversations: jest.fn(() => () => {}) }));
jest.mock('../../services/messagesApi', () => ({
  messagesApi: {
    list: jest.fn(), create: jest.fn(), contacts: jest.fn(), lookup: jest.fn(), update: jest.fn(),
    addMembers: jest.fn(), setRole: jest.fn(), removeMember: jest.fn(), accept: jest.fn(), markRead: jest.fn(),
    typing: jest.fn(), block: jest.fn(), markDelivered: jest.fn(),
  },
}));

const member = (userId, name, extra = {}) => ({
  userId, name, hasAvatar: false, role: 'MEMBER', state: 'ACTIVE', joinedAt: '2026-11-19T10:00:00Z', joinedSeq: 1,
  deliveredSeq: 3, readSeq: 3, ...extra,
});
const me = (extra = {}) => ({ role: 'ADMIN', state: 'ACTIVE', joinedSeq: 1, deliveredSeq: 3, readSeq: 1, muted: false,
  pinned: false,
  archived: false, ...extra });
const conversation = (id, kind, members, extra = {}) => ({
  id, kind, boardId: null, boardName: null, groupId: 'AA==', epoch: 1, needsCommit: false, historyVisibility: 'JOINED', whoCanAdd: 'ADMINS', lastSeq: 3,
  createdAt: '2026-11-19T10:00:00Z', lastActivityAt: '2026-11-19T10:00:00Z', unread: 0, me: me(), members, ...extra,
});

const ania = member(1, 'Ania Nowak', { role: 'ADMIN' });
const bartek = member(2, 'Bartek');
const celina = member(3, 'Celina', { state: 'REQUEST' });
const direct = conversation(5, 'DIRECT', [ania, { ...bartek, role: 'ADMIN' }], { unread: 2 });
const group = conversation(6, 'GROUP', [ania, bartek, celina], { me: me({ pinned: true }) });
const request = conversation(7, 'DIRECT', [ania, member(4, 'Darek')], { me: me({ state: 'REQUEST' }) });
const archived = conversation(8, 'DIRECT', [ania, member(9, 'Ewa')], { me: me({ archived: true }) });
const channel = conversation(10, 'BOARD', [ania, bartek, member(11, 'Viola', { role: 'VIEWER' })],
  { boardId: 4, boardName: 'Website relaunch', unread: 4 });
const viewing = conversation(12, 'BOARD', [member(13, 'Olga', { role: 'ADMIN' }), ania],
  { boardId: 5, boardName: 'Read only board', me: me({ role: 'VIEWER' }) });

const text = (seq, id, senderId, value, extra = {}) => ({
  conversationId: 5, seq, id, senderId, sentAt: '2026-11-19T10:00:00Z', kind: 'text', text: value, replyTo: null,
  editedAt: null, deleted: false, reactions: {}, notice: null, ...extra,
});

function fakeMessenger(overrides = {}) {
  return {
    device: jest.fn(async () => ({ userId: 1, deviceId: 10 })),
    acceptWelcomes: jest.fn(async () => []),
    sync: jest.fn(async () => ({ outcome: 'synced', items: [], cursor: 3 })),
    settle: jest.fn(async () => null),
    send: jest.fn(async (target, payload) => ({
      items: payload.t === 'text' ? [text(9, payload.id, 1, payload.text)] : [],
      seq: target.lastSeq + 1, createdAt: '2026-11-19T10:05:00Z',
    })),
    rename: jest.fn(async () => {}),
    checkTrust: jest.fn(async () => []),
    trustPaused: jest.fn(async () => false),
    resumeSending: jest.fn(async () => undefined),
    forgetDirectory: jest.fn(),
    directory: jest.fn(async () => []),
    history: jest.fn(async () => []),
    groupNames: jest.fn(async () => ({ 6: 'Launch team' })),
    verification: jest.fn(async () => ({ digits: '12345'.repeat(12), identityKey: 'key', verified: false })),
    setVerified: jest.fn(async () => {}),
    ...overrides,
  };
}

function renderMessages(messenger, initial = null) {
  return render(
    <MemoryRouter>
      <MessagesProvider messenger={messenger} initialConversationId={initial}>
        <ConversationList />
        <Thread />
      </MessagesProvider>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  jest.clearAllMocks();
  messagesApi.list.mockResolvedValue([direct, group, request, archived]);
  messagesApi.contacts.mockResolvedValue([
    { id: 2, name: 'Bartek', email: 'b@example.com', hasAvatar: false, messaging: true },
    { id: 3, name: 'Celina', email: 'c@example.com', hasAvatar: false, messaging: false },
  ]);
  messagesApi.markRead.mockResolvedValue();
  messagesApi.typing.mockResolvedValue();
  messagesApi.markDelivered.mockResolvedValue();
  window.HTMLElement.prototype.scrollIntoView = jest.fn();
});

describe('the messages page', () => {
  test.each([
    ['off', 'messages.gate.off'],
    ['notSetUp', 'messages.gate.setUp'],
    ['elsewhere', 'messages.gate.unlock'],
  ])('when keys are %s it explains what to do', (state, message) => {
    useMessagingState.mockReturnValue({ state });
    render(<MemoryRouter><Messages /></MemoryRouter>);
    expect(screen.getByText(message)).toBeInTheDocument();
  });

  test('waits while the keys load, then shows the conversations', async () => {
    useMessagingState.mockReturnValue({ state: 'loading' });
    const page = () => (
      <MemoryRouter>
        <MessagesProvider messenger={fakeMessenger()}><Messages /></MessagesProvider>
      </MemoryRouter>
    );
    const { rerender } = render(page());
    expect(screen.getByText('app.loading')).toBeInTheDocument();

    useMessagingState.mockReturnValue({ state: 'ready' });
    rerender(page());
    expect(await screen.findByText('messages.empty.title', { selector: 'h2' })).toBeInTheDocument();
    expect((await screen.findAllByRole('button', { name: /Bartek/ })).length).toBeGreaterThan(0);
  });
});

describe('the unread count', () => {
  function Count() {
    return <output data-testid="unread">{useUnreadMessages()}</output>;
  }

  test('is zero outside the provider', () => {
    render(<Count />);
    expect(screen.getByTestId('unread')).toHaveTextContent('0');
  });

  test('adds up active, unmuted, unarchived conversations only', async () => {
    messagesApi.list.mockResolvedValue([
      conversation(20, 'DIRECT', [ania, bartek], { unread: 3 }),
      conversation(21, 'DIRECT', [ania, bartek], { unread: 5, me: me({ muted: true }) }),
      conversation(22, 'DIRECT', [ania, bartek], { unread: 7, me: me({ archived: true }) }),
      conversation(23, 'DIRECT', [ania, bartek], { unread: 9, me: me({ state: 'REQUEST' }) }),
      conversation(24, 'BOARD', [ania, bartek], { unread: 4, boardId: 4, boardName: 'Board' }),
    ]);
    render(<MessagesProvider messenger={fakeMessenger()}><Count /></MessagesProvider>);

    await waitFor(() => expect(screen.getByTestId('unread')).toHaveTextContent('7'));
  });

  test('a provider that is switched off asks for nothing and counts nothing', async () => {
    render(<MessagesProvider messenger={fakeMessenger()} enabled={false}><Count /></MessagesProvider>);

    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(messagesApi.list).not.toHaveBeenCalled();
    expect(screen.getByTestId('unread')).toHaveTextContent('0');
  });
});

describe('the address of the messages page', () => {
  function Where() {
    return <output data-testid="where">{useLocation().search}</output>;
  }

  const renderAt = (address) => {
    useMessagingState.mockReturnValue({ state: 'ready' });
    return render(
      <MemoryRouter initialEntries={[address]}>
        <MessagesProvider messenger={fakeMessenger()}><Messages /><Where /></MessagesProvider>
      </MemoryRouter>,
    );
  };

  test('opens the conversation it names, and follows the selection from then on', async () => {
    renderAt('/messages?c=6');

    expect(await screen.findByLabelText('messages.composer.label')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Launch team', level: 2 })).toBeInTheDocument();
    expect(screen.getByTestId('where')).toHaveTextContent('?c=6');

    fireEvent.click(screen.getByRole('button', { name: /Bartek/ }));
    await waitFor(() => expect(screen.getByTestId('where')).toHaveTextContent('?c=5'));

    fireEvent.click(screen.getByRole('button', { name: 'messages.back' }));
    await waitFor(() => expect(screen.getByTestId('where')).toBeEmptyDOMElement());
  });

  test('drops an address that names a conversation which is not there', async () => {
    renderAt('/messages?c=999');

    expect(await screen.findByText('messages.empty.title', { selector: 'h2' })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('where')).toBeEmptyDOMElement());
  });

  test('without an address it opens nothing by itself', async () => {
    renderAt('/messages');

    expect((await screen.findAllByRole('button', { name: /Bartek/ })).length).toBeGreaterThan(0);
    expect(screen.getByText('messages.empty.title', { selector: 'h2' })).toBeInTheDocument();
    expect(screen.queryByLabelText('messages.composer.label')).not.toBeInTheDocument();
  });
});

describe('the conversation list', () => {
  test('puts requests first, pinned before the rest, keeps archived ones folded and searches by title', async () => {
    renderMessages(fakeMessenger());

    const requests = await screen.findByRole('region', { name: 'messages.list.requests' });
    expect(within(requests).getByRole('button', { name: /Darek/ })).toBeInTheDocument();
    const rows = screen.getAllByRole('button', { name: /Launch team|Bartek/ });
    expect(rows[0]).toHaveTextContent('Launch team');
    expect(screen.getByLabelText('messages.list.unread:2')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Ewa/ })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'messages.list.archived:1' }));
    expect(screen.getByRole('button', { name: /Ewa/ })).toBeInTheDocument();

    fireEvent.change(screen.getByPlaceholderText('messages.list.search'), { target: { value: 'launch' } });
    expect(screen.queryByRole('button', { name: /Bartek/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Launch team/ })).toBeInTheDocument();
  });

  test('says when there is nothing to show', async () => {
    messagesApi.list.mockResolvedValue([]);
    renderMessages(fakeMessenger());
    expect(await screen.findByText('messages.list.none')).toBeInTheDocument();
  });
});

describe('a thread', () => {
  test('shows the archive, then what sync brings, marks it read and runs the trust check', async () => {
    const messenger = fakeMessenger({
      history: jest.fn(async () => [text(2, 'a', 2, 'from the archive')]),
      sync: jest.fn(async () => ({ outcome: 'synced', items: [text(3, 'b', 1, 'just synced', { replyTo: 'a' })] })),
      checkTrust: jest.fn(async () => [{ ...text(3.001, 'n', null, ''), kind: 'notice',
        notice: { code: 'identity-changed', userId: 2 } }]),
    });
    renderMessages(messenger, 5);

    expect(await screen.findByText('from the archive', { selector: 'p' })).toBeInTheDocument();
    expect(await screen.findByText('just synced')).toBeInTheDocument();
    expect(await screen.findByText('messages.notice.identity-changed:Bartek')).toBeInTheDocument();
    expect(messagesApi.markRead).toHaveBeenCalledWith(5, 3);
    const quote = screen.getByText('just synced').closest('.message-bubble').querySelector('blockquote');
    expect(quote).toHaveTextContent('from the archive');
  });

  test('checks contact keys on opening and on membership changes, and only once a minute for new messages', async () => {
    jest.useFakeTimers();
    try {
      const messenger = fakeMessenger();
      const settle = () => act(async () => { await jest.advanceTimersByTimeAsync(10); });
      renderMessages(messenger, 5);
      await settle();
      expect(messenger.checkTrust).toHaveBeenCalledTimes(1);
      const [handle] = watchConversations.mock.calls[0];

      for (const lastSeq of [4, 5]) {
        messagesApi.list.mockResolvedValue([{ ...direct, lastSeq }, group, request, archived]);
        await act(async () => handle({ type: 'MESSAGE', conversationId: 5, seq: lastSeq, userId: 2 }));
        await settle();
      }
      expect(messenger.sync.mock.calls.filter(([each]) => each.id === 5).length).toBeGreaterThan(2);
      expect(messenger.checkTrust).toHaveBeenCalledTimes(1);

      await act(async () => { await jest.advanceTimersByTimeAsync(TRUST_CHECK_MS); });
      expect(messenger.checkTrust).toHaveBeenCalledTimes(2);

      await act(async () => handle({ type: 'MEMBERS', conversationId: 6, seq: null, userId: 2 }));
      await settle();
      expect(messenger.checkTrust).toHaveBeenCalledTimes(2);

      await act(async () => handle({ type: 'MEMBERS', conversationId: null, seq: null, userId: 2 }));
      await settle();
      expect(messenger.checkTrust).toHaveBeenCalledTimes(3);

      fireEvent.click(screen.getByRole('button', { name: /Launch team/ }));
      await settle();
      fireEvent.click(screen.getByRole('button', { name: /Bartek/ }));
      await settle();
      expect(messenger.checkTrust).toHaveBeenCalledTimes(5);
    } finally {
      jest.useRealTimers();
    }
  });

  test('pauses sending while contact keys cannot be verified, until the person sends anyway', async () => {
    let paused = true;
    const messenger = fakeMessenger({
      trustPaused: jest.fn(async () => paused),
      resumeSending: jest.fn(async () => { paused = false; }),
    });
    renderMessages(messenger, 5);

    expect(await screen.findByText('messages.trust.paused')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'messages.trust.sendAnyway' }));

    await waitFor(() => expect(screen.queryByText('messages.trust.paused')).not.toBeInTheDocument());
    expect(messenger.resumeSending).toHaveBeenCalled();
  });

  test('a pause state that cannot be read leaves sending open', async () => {
    const messenger = fakeMessenger({ trustPaused: jest.fn(async () => { throw new Error('worker gone'); }) });
    renderMessages(messenger, 5);

    expect(await screen.findByLabelText('messages.composer.label')).toBeInTheDocument();
    await waitFor(() => expect(messenger.trustPaused).toHaveBeenCalled());
    expect(screen.queryByText('messages.trust.paused')).not.toBeInTheDocument();
  });

  test('a send the messenger refuses because keys cannot be verified shows the pause', async () => {
    const refused = Object.assign(new Error('paused'), { code: 'LOG_UNVERIFIED' });
    const messenger = fakeMessenger({ send: jest.fn(async () => { throw refused; }) });
    renderMessages(messenger, 5);
    const field = await screen.findByLabelText('messages.composer.label');

    fireEvent.change(field, { target: { value: 'hello' } });
    fireEvent.keyDown(field, { key: 'Enter' });

    expect(await screen.findByText('messages.trust.paused')).toBeInTheDocument();
  });

  test('sends on Enter, keeps Shift+Enter as a new line, and tells the others it is typing', async () => {
    const messenger = fakeMessenger();
    renderMessages(messenger, 5);
    const field = await screen.findByLabelText('messages.composer.label');

    fireEvent.change(field, { target: { value: 'hello' } });
    fireEvent.keyDown(field, { key: 'Enter', shiftKey: true });
    expect(messenger.send).not.toHaveBeenCalled();
    fireEvent.keyDown(field, { key: 'Enter' });

    await waitFor(() => expect(messenger.send).toHaveBeenCalledWith(expect.objectContaining({ id: 5 }),
      expect.objectContaining({ t: 'text', text: 'hello' })));
    expect(await screen.findByText('hello')).toBeInTheDocument();
    expect(field).toHaveValue('');
    expect(messagesApi.typing).toHaveBeenCalledWith(5);
  });

  test('an archive that cannot be read leaves the thread to what sync brings', async () => {
    const messenger = fakeMessenger({
      history: jest.fn(async () => { throw new Error('archive'); }),
      sync: jest.fn(async () => ({ outcome: 'synced', items: [text(3, 'b', 1, 'only from sync')], cursor: 3 })),
    });
    renderMessages(messenger, 5);

    expect(await screen.findByText('only from sync')).toBeInTheDocument();
  });

  test('a failed send keeps the text and says so', async () => {
    const messenger = fakeMessenger({ send: jest.fn(async () => { throw new Error(''); }) });
    renderMessages(messenger, 5);
    const field = await screen.findByLabelText('messages.composer.label');

    fireEvent.change(field, { target: { value: 'lost?' } });
    fireEvent.click(screen.getByRole('button', { name: 'messages.composer.send' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('messages.errors.send');
    expect(field).toHaveValue('lost?');
  });

  test('replies, edits, reacts and deletes from a message\'s menu', async () => {
    const messenger = fakeMessenger({
      history: jest.fn(async () => [text(2, 'mine', 1, 'my words', { reactions: { '👍': [2] } }), text(3, 'theirs', 2, 'their words')]),
    });
    renderMessages(messenger, 5);
    await screen.findByText('their words');
    const menus = () => screen.getAllByRole('button', { name: 'messages.message.actions' });

    fireEvent.click(menus()[1]);
    expect(screen.queryByRole('menuitem', { name: 'messages.message.edit' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('menuitem', { name: 'messages.message.reply' }));
    expect(screen.getByText('messages.composer.replying:Bartek')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('messages.composer.label'), { target: { value: 'answer' } });
    fireEvent.click(screen.getByRole('button', { name: 'messages.composer.send' }));
    await waitFor(() => expect(messenger.send).toHaveBeenLastCalledWith(expect.anything(),
      expect.objectContaining({ t: 'text', replyTo: 'theirs' })));

    fireEvent.click(menus()[0]);
    fireEvent.click(screen.getByRole('menuitem', { name: 'messages.message.edit' }));
    const field = screen.getByLabelText('messages.composer.label');
    expect(field).toHaveValue('my words');
    fireEvent.change(field, { target: { value: 'better words' } });
    fireEvent.keyDown(field, { key: 'Enter' });
    await waitFor(() => expect(messenger.send).toHaveBeenLastCalledWith(expect.anything(),
      expect.objectContaining({ t: 'edit', target: 'mine', text: 'better words' })));

    fireEvent.click(screen.getByRole('button', { name: 'messages.message.reaction:1' }));
    await waitFor(() => expect(messenger.send).toHaveBeenLastCalledWith(expect.anything(),
      expect.objectContaining({ t: 'react', target: 'mine', emoji: '👍', on: true })));

    fireEvent.click(menus()[1]);
    fireEvent.click(screen.getByRole('menuitem', { name: 'messages.message.react:❤️' }));
    await waitFor(() => expect(messenger.send).toHaveBeenLastCalledWith(expect.anything(),
      expect.objectContaining({ t: 'react', target: 'theirs', emoji: '❤️', on: true })));

    fireEvent.click(menus()[0]);
    fireEvent.click(screen.getByRole('menuitem', { name: 'messages.message.delete' }));
    await waitFor(() => expect(messenger.send).toHaveBeenLastCalledWith(expect.anything(),
      expect.objectContaining({ t: 'delete', target: 'mine' })));
  });

  test('own messages show sent, delivered and read, counting only people who were there', async () => {
    const people = [ania, { ...bartek, deliveredSeq: 6, readSeq: 4 }, { ...celina, state: 'ACTIVE', joinedSeq: 6, deliveredSeq: 6, readSeq: 6 }];
    messagesApi.list.mockResolvedValue([conversation(6, 'GROUP', people, { lastSeq: 7 })]);
    renderMessages(fakeMessenger({
      history: jest.fn(async () => [
        text(4, 'r', 1, 'read by all'),
        text(5, 'd', 1, 'delivered to all'),
        text(7, 's', 1, 'only sent'),
        text(8, 'theirs', 2, 'not mine'),
        text(9, 'gone', 1, '', { deleted: true }),
      ]),
    }), 6);

    const statusOf = async (words) => (await screen.findByText(words)).closest('.message-bubble')
      .querySelector('.message-status')?.getAttribute('aria-label') ?? null;
    expect(await statusOf('read by all')).toBe('messages.status.read');
    expect(await statusOf('delivered to all')).toBe('messages.status.delivered');
    expect(await statusOf('only sent')).toBe('messages.status.sent');
    expect(await statusOf('not mine')).toBeNull();
    expect(screen.getByText('messages.message.deleted').closest('.message-bubble').querySelector('.message-status')).toBeNull();
  });

  test('a message to nobody else stays sent', async () => {
    messagesApi.list.mockResolvedValue([conversation(6, 'GROUP', [ania], { lastSeq: 2 })]);
    renderMessages(fakeMessenger({ history: jest.fn(async () => [text(2, 'alone', 1, 'just me')]) }), 6);
    expect((await screen.findByText('just me')).closest('.message-bubble').querySelector('.message-status'))
      .toHaveAttribute('aria-label', 'messages.status.sent');
  });

  test('conversations with news are synced in the background and reported as delivered', async () => {
    const behind = conversation(9, 'DIRECT', [ania, member(2, 'Bartek')], { lastSeq: 7, me: me({ deliveredSeq: 3 }) });
    const waiting = conversation(10, 'DIRECT', [ania, member(4, 'Darek')], { lastSeq: 2, me: me({ deliveredSeq: 0 }) });
    messagesApi.list.mockResolvedValue([direct, behind, waiting]);
    const messenger = fakeMessenger({
      sync: jest.fn(async (target) => (target.id === 9
        ? { outcome: 'synced', items: [text(7, 'x', 2, 'arrived')], cursor: 7 }
        : { outcome: 'waiting', items: [], cursor: 0 })),
    });
    renderMessages(messenger, 5);

    await waitFor(() => expect(messagesApi.markDelivered).toHaveBeenCalledWith(9, 7));
    expect(messenger.sync).toHaveBeenCalledWith(expect.objectContaining({ id: 10 }));
    expect(messagesApi.markDelivered).not.toHaveBeenCalledWith(10, expect.anything());
    expect(messagesApi.markDelivered).not.toHaveBeenCalledWith(5, expect.anything());
  });

  test('a background sync that fails reports nothing and is tried again on the next change', async () => {
    const behind = conversation(9, 'DIRECT', [ania, member(2, 'Bartek')], { lastSeq: 7, me: me({ deliveredSeq: 3 }) });
    messagesApi.list.mockResolvedValue([direct, behind]);
    const sync = jest.fn(async (target) => {
      if (target.id === 9) throw new Error('offline');
      return { outcome: 'synced', items: [], cursor: 3 };
    });
    renderMessages(fakeMessenger({ sync }), 5);

    await waitFor(() => expect(sync).toHaveBeenCalledWith(expect.objectContaining({ id: 9 })));
    messagesApi.list.mockResolvedValue([direct, { ...behind, lastSeq: 8 }]);
    const [handle] = watchConversations.mock.calls[0];
    await act(async () => handle({ type: 'MESSAGE', conversationId: 9, seq: 8, userId: 2 }));

    await waitFor(() => expect(sync.mock.calls.filter(([target]) => target.id === 9)).toHaveLength(2));
    expect(messagesApi.markDelivered).not.toHaveBeenCalled();
  });

  test('a draft is dropped with Escape or its close button', async () => {
    renderMessages(fakeMessenger({ history: jest.fn(async () => [text(2, 'x', 2, 'something')]) }), 5);
    await screen.findByText('something');
    const openReply = () => {
      fireEvent.click(screen.getByRole('button', { name: 'messages.message.actions' }));
      fireEvent.click(screen.getByRole('menuitem', { name: 'messages.message.reply' }));
    };

    openReply();
    fireEvent.keyDown(screen.getByLabelText('messages.composer.label'), { key: 'Escape' });
    expect(screen.queryByText('messages.composer.replying:Bartek')).not.toBeInTheDocument();
    openReply();
    fireEvent.click(screen.getByRole('button', { name: 'messages.composer.cancelDraft' }));
    expect(screen.queryByText('messages.composer.replying:Bartek')).not.toBeInTheDocument();
  });

  test('deleted messages, edits, notices and a missing reply all read sensibly', async () => {
    renderMessages(fakeMessenger({
      history: jest.fn(async () => [
        text(2, 'gone', 2, '', { deleted: true }),
        text(3, 'fixed', 2, 'fixed text', { editedAt: '2026-11-19T10:05:00Z', replyTo: 'nowhere' }),
        { ...text(3.001, 'joined', null, ''), kind: 'notice', notice: { code: 'joined', userId: 77 } },
      ]),
    }), 5);

    expect(await screen.findByText('messages.message.deleted')).toBeInTheDocument();
    expect(screen.getByText('messages.message.edited')).toBeInTheDocument();
    expect(screen.getByText('messages.message.replyMissing')).toBeInTheDocument();
    expect(screen.getByText('messages.notice.joined:messages.formerMember')).toBeInTheDocument();
  });

  test.each([
    ['waiting', 'messages.thread.waiting'],
    ['removed', 'messages.thread.removed'],
  ])('a %s thread says so and cannot be written in', async (outcome, message) => {
    renderMessages(fakeMessenger({ sync: jest.fn(async () => ({ outcome, items: [] })) }), 5);
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.getByLabelText('messages.composer.label')).toBeDisabled();
  });

  test('a thread that fails to sync says so, and a missing conversation reads as removed', async () => {
    const failing = renderMessages(fakeMessenger({ sync: jest.fn(async () => { throw new Error('down'); }) }), 5);
    expect(await screen.findByText('messages.thread.failed')).toBeInTheDocument();
    failing.unmount();

    const { ApiError } = jest.requireActual('../../services/apiError');
    renderMessages(fakeMessenger({ sync: jest.fn(async () => { throw new ApiError('gone', { status: 404 }); }) }), 5);
    expect(await screen.findByText('messages.thread.removed')).toBeInTheDocument();
  });

  test('a request can be accepted, declined or blocked', async () => {
    messagesApi.accept.mockResolvedValue(request);
    messagesApi.removeMember.mockResolvedValue(true);
    messagesApi.block.mockResolvedValue();
    renderMessages(fakeMessenger(), 7);

    expect(await screen.findByText('messages.request.direct:Darek')).toBeInTheDocument();
    expect(screen.getByLabelText('messages.composer.label')).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'messages.request.accept' }));
    await waitFor(() => expect(messagesApi.accept).toHaveBeenCalledWith(7));
    await waitFor(() => expect(screen.getByRole('button', { name: 'messages.request.block' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'messages.request.block' }));
    await waitFor(() => expect(messagesApi.block).toHaveBeenCalledWith(4));
  });

  test('declining a request leaves it', async () => {
    messagesApi.removeMember.mockResolvedValue(true);
    renderMessages(fakeMessenger(), 7);
    fireEvent.click(await screen.findByRole('button', { name: 'messages.request.decline' }));
    await waitFor(() => expect(messagesApi.removeMember).toHaveBeenCalledWith(7, 1));
  });

  test('live events refresh the list, show who is typing and pick up welcomes', async () => {
    const messenger = fakeMessenger({ acceptWelcomes: jest.fn(async () => [6]) });
    renderMessages(messenger, 5);
    await screen.findByLabelText('messages.composer.label');
    const [handle, onLive] = watchConversations.mock.calls[0];

    act(() => handle({ type: 'TYPING', conversationId: 5, seq: null, userId: 2 }));
    expect(screen.getByText('messages.thread.typingOne:Bartek')).toBeInTheDocument();
    act(() => handle({ type: 'TYPING', conversationId: 5, seq: null, userId: 1 }));
    expect(screen.getByText('messages.thread.typingMany:2')).toBeInTheDocument();

    const before = messagesApi.list.mock.calls.length;
    await act(async () => handle({ type: 'MESSAGE', conversationId: 5, seq: 4, userId: 2 }));
    await act(async () => handle({ type: 'MEMBERS', conversationId: 5, seq: null, userId: 2 }));
    await act(async () => handle({ type: 'WELCOME', conversationId: 6, seq: 1, userId: 2 }));
    await act(async () => onLive());
    await waitFor(() => expect(messagesApi.list.mock.calls.length).toBeGreaterThan(before));
    expect(messenger.forgetDirectory).toHaveBeenCalledWith(5);
    expect(messenger.acceptWelcomes).toHaveBeenCalledTimes(2);
  });

  test('other people\'s receipts move the ticks without reading the list again', async () => {
    renderMessages(fakeMessenger({ history: jest.fn(async () => [text(3, 'a', 1, 'are you there')]) }), 6);
    await screen.findByText('are you there');
    await waitFor(() => expect(messagesApi.markRead).toHaveBeenCalled());
    const [handle] = watchConversations.mock.calls[0];
    messagesApi.list.mockResolvedValue([{ ...group, lastSeq: 3, members: [ania, { ...bartek, readSeq: 1, deliveredSeq: 1 }] }]);
    await act(async () => handle({ type: 'MEMBERS', conversationId: 6, seq: null, userId: 2 }));
    expect(await screen.findByLabelText('messages.status.sent')).toBeInTheDocument();
    const before = messagesApi.list.mock.calls.length;

    act(() => handle({ type: 'DELIVERED', conversationId: 6, seq: 3, userId: 2 }));
    expect(screen.getByLabelText('messages.status.delivered')).toBeInTheDocument();
    act(() => handle({ type: 'READ', conversationId: 6, seq: 3, userId: 2 }));
    expect(screen.getByLabelText('messages.status.read')).toBeInTheDocument();
    act(() => handle({ type: 'DELIVERED', conversationId: 6, seq: 2, userId: 2 }));
    expect(screen.getByLabelText('messages.status.read')).toBeInTheDocument();
    expect(messagesApi.list.mock.calls.length).toBe(before);
  });

  describe('the list of conversations', () => {
    const quiet = { ...direct, unread: 0, me: me({ readSeq: 3 }) };
    const other = { ...group, unread: 0, me: me({ readSeq: 3 }) };
    const news = (seq, userId = 2, conversationId = 5) => ({ type: 'MESSAGE', conversationId, seq, userId });
    const settle = () => act(async () => { await new Promise((resolve) => setTimeout(resolve, 20)); });

    async function opened(messenger = fakeMessenger()) {
      messagesApi.list.mockResolvedValue([quiet, other]);
      renderMessages(messenger, 5);
      await screen.findByLabelText('messages.composer.label');
      await settle();
      messagesApi.list.mockClear();
      return watchConversations.mock.calls[0][0];
    }

    test('is not loaded again for a message received and read', async () => {
      const messenger = fakeMessenger();
      const handle = await opened(messenger);
      messenger.sync.mockClear();

      await act(async () => handle(news(4)));
      await waitFor(() => expect(messagesApi.markRead).toHaveBeenCalledWith(5, 4));
      await act(async () => handle({ type: 'READ', conversationId: 5, seq: 4, userId: 1 }));
      await settle();

      expect(messenger.sync).toHaveBeenCalledWith(expect.objectContaining({ id: 5, lastSeq: 4 }));
      expect(screen.queryByLabelText(/messages.list.unread/)).not.toBeInTheDocument();
      expect(messagesApi.list).not.toHaveBeenCalled();
    });

    test('is not loaded again for a message in another chat, which counts as unread', async () => {
      const handle = await opened(fakeMessenger({ sync: jest.fn(async (target) => ({ outcome: 'synced', items: [], cursor: target.lastSeq })) }));

      await act(async () => handle(news(4, 2, 6)));
      await waitFor(() => expect(messagesApi.markDelivered).toHaveBeenCalledWith(6, 4));
      await settle();

      expect(screen.getByLabelText('messages.list.unread:1')).toBeInTheDocument();
      expect(messagesApi.list).not.toHaveBeenCalled();
    });

    test('is not loaded again for a message sent, whichever of the answer and the announcement comes first', async () => {
      const handle = await opened();

      fireEvent.change(screen.getByLabelText('messages.composer.label'), { target: { value: 'on my way' } });
      fireEvent.click(screen.getByRole('button', { name: 'messages.composer.send' }));
      expect(await screen.findByText('on my way')).toBeInTheDocument();
      await act(async () => handle(news(4, 1)));
      await act(async () => handle(news(5, 1)));
      await settle();

      expect(messagesApi.markRead).not.toHaveBeenCalled();
      expect(messagesApi.list).not.toHaveBeenCalled();
    });

    test('is loaded again when an announcement was missed', async () => {
      const handle = await opened();

      await act(async () => handle(news(6)));
      await settle();

      expect(messagesApi.list).toHaveBeenCalledTimes(1);
    });

    test('is loaded again when a load was already under way, because that one may be too old', async () => {
      const handle = await opened();
      messagesApi.list.mockReturnValueOnce(new Promise(() => {}));
      messagesApi.list.mockResolvedValue([{ ...quiet, lastSeq: 4, unread: 1 }, other]);

      await act(async () => handle({ type: 'MEMBERS', conversationId: 6, seq: null, userId: 2 }));
      await act(async () => handle(news(4)));
      await waitFor(() => expect(messagesApi.markRead).toHaveBeenCalledWith(5, 4));

      expect(messagesApi.list).toHaveBeenCalledTimes(2);
    });

    test('is loaded again with the first news after five minutes, for what nothing announces', async () => {
      const handle = await opened();
      const later = Date.now() + LIST_MAX_AGE_MS;
      const clock = jest.spyOn(Date, 'now').mockReturnValue(later);
      try {
        await act(async () => handle(news(4)));
        await settle();
        expect(messagesApi.list).toHaveBeenCalledTimes(1);
      } finally {
        clock.mockRestore();
      }
    });

    test('a message that lands while the one before is being fetched is fetched too', async () => {
      let release;
      const sync = jest.fn(async (target) => {
        if (target.id === 6 && target.lastSeq === 4) await new Promise((resolve) => { release = resolve; });
        return { outcome: 'synced', items: [], cursor: target.lastSeq };
      });
      const handle = await opened(fakeMessenger({ sync }));

      await act(async () => handle(news(4, 2, 6)));
      await waitFor(() => expect(release).toBeDefined());
      await act(async () => handle(news(5, 2, 6)));
      await settle();
      await act(async () => release());

      await waitFor(() => expect(messagesApi.markDelivered).toHaveBeenCalledWith(6, 5));
    });
  });

  test('typing notices fade after a few seconds', async () => {
    jest.useFakeTimers();
    try {
      renderMessages(fakeMessenger(), 5);
      await act(async () => { await Promise.resolve(); });
      const [handle] = watchConversations.mock.calls[0];
      act(() => handle({ type: 'TYPING', conversationId: 5, seq: null, userId: 2 }));
      expect(screen.getByText('messages.thread.typingOne:Bartek')).toBeInTheDocument();
      act(() => jest.advanceTimersByTime(7000));
      expect(screen.queryByText('messages.thread.typingOne:Bartek')).not.toBeInTheDocument();
    } finally {
      jest.useRealTimers();
    }
  });

  test('going back on a phone clears the selection', async () => {
    renderMessages(fakeMessenger(), 5);
    fireEvent.click(await screen.findByRole('button', { name: 'messages.back' }));
    expect(screen.queryByLabelText('messages.composer.label')).not.toBeInTheDocument();
  });
});

describe('board channels', () => {
  beforeEach(() => {
    messagesApi.list.mockResolvedValue([direct, channel, viewing]);
  });

  test('sit in a section of their own under the board\'s name, ahead of the people', async () => {
    renderMessages(fakeMessenger());

    const boards = await screen.findByRole('region', { name: 'messages.list.boards' });
    expect(within(boards).getByRole('button', { name: /Website relaunch/ })).toBeInTheDocument();
    expect(within(boards).getByRole('button', { name: /Read only board/ })).toBeInTheDocument();
    expect(within(boards).getByLabelText('messages.list.unread:4')).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'messages.list.boards' }).textContent).not.toMatch(/Bartek/);
    expect(screen.getByText('messages.list.people')).toBeInTheDocument();
  });

  test('a thread names its senders, counts the board\'s members and takes a message from an editor', async () => {
    const messenger = fakeMessenger({
      history: jest.fn(async () => [text(2, 'a', 2, 'review is over its limit', { conversationId: 10 })]),
    });
    renderMessages(messenger, 10);

    expect(await screen.findByText('review is over its limit')).toBeInTheDocument();
    expect(screen.getByText('Bartek', { selector: '.message-sender' })).toBeInTheDocument();
    expect(screen.getByText('messages.thread.boardMembers:3')).toBeInTheDocument();
    expect(screen.getByLabelText('messages.composer.label')).toBeEnabled();
  });

  test('a viewer reads the thread and has no composer, only the reason', async () => {
    renderMessages(fakeMessenger({ history: jest.fn(async () => [text(2, 'a', 13, 'welcome', { conversationId: 12 })]) }), 12);

    expect(await screen.findByText('welcome')).toBeInTheDocument();
    expect(screen.getByRole('note')).toHaveTextContent('messages.thread.readOnly');
    expect(screen.queryByLabelText('messages.composer.label')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'messages.composer.send' })).not.toBeInTheDocument();
  });

  test('the details follow the board: no adding, removing, promoting or leaving, and only the owner sets history', async () => {
    messagesApi.update.mockResolvedValue(channel);
    renderMessages(fakeMessenger(), 10);
    fireEvent.click(await screen.findByRole('button', { name: 'messages.details.open' }));
    const panel = screen.getByRole('complementary', { name: 'messages.details.title' });

    expect(within(panel).getByText('messages.details.followsBoard')).toBeInTheDocument();
    expect(within(panel).getByText('messages.details.owner')).toBeInTheDocument();
    expect(within(panel).getByText('messages.details.viewer')).toBeInTheDocument();
    for (const name of ['messages.details.addPeople', 'messages.details.remove', 'messages.details.makeAdmin',
      'messages.details.leave']) {
      expect(within(panel).queryByRole('button', { name })).not.toBeInTheDocument();
    }
    expect(within(panel).queryByLabelText('messages.settings.whoCanAdd')).not.toBeInTheDocument();
    expect(within(panel).queryByLabelText('messages.details.name')).not.toBeInTheDocument();

    fireEvent.change(within(panel).getByLabelText('messages.settings.history'), { target: { value: 'DAYS_30' } });
    await waitFor(() => expect(messagesApi.update).toHaveBeenCalledWith(10, { historyVisibility: 'DAYS_30' }));
  });

  test('a member who does not own the board cannot change the history setting', async () => {
    renderMessages(fakeMessenger(), 12);
    fireEvent.click(await screen.findByRole('button', { name: 'messages.details.open' }));
    const panel = screen.getByRole('complementary', { name: 'messages.details.title' });

    expect(within(panel).queryByLabelText('messages.settings.history')).not.toBeInTheDocument();
    expect(within(panel).getByLabelText('messages.details.muted')).toBeInTheDocument();
  });
});

describe('the details panel', () => {
  async function openDetails(messenger, id) {
    renderMessages(messenger, id);
    fireEvent.click(await screen.findByRole('button', { name: 'messages.details.open' }));
    return screen.getByRole('complementary', { name: 'messages.details.title' });
  }

  test('lets a group admin rename, set roles, remove people, change settings and preferences, and leave', async () => {
    messagesApi.setRole.mockResolvedValue(group);
    messagesApi.removeMember.mockResolvedValue(true);
    messagesApi.update.mockResolvedValue(group);
    const messenger = fakeMessenger();
    const panel = await openDetails(messenger, 6);

    await waitFor(() => expect(within(panel).getByLabelText('messages.details.name')).toBeInTheDocument());
    fireEvent.change(within(panel).getByLabelText('messages.details.name'), { target: { value: 'New name' } });
    fireEvent.click(within(panel).getByRole('button', { name: 'messages.details.rename' }));
    await waitFor(() => expect(messenger.rename).toHaveBeenCalledWith(expect.objectContaining({ id: 6 }), 'New name'));

    fireEvent.click(within(panel).getAllByRole('button', { name: 'messages.details.makeAdmin' })[0]);
    await waitFor(() => expect(messagesApi.setRole).toHaveBeenCalledWith(6, 2, 'ADMIN'));
    fireEvent.click(within(panel).getAllByRole('button', { name: 'messages.details.remove' })[1]);
    await waitFor(() => expect(messagesApi.removeMember).toHaveBeenCalledWith(6, 3));
    expect(within(panel).getByText('messages.details.invited')).toBeInTheDocument();

    fireEvent.change(within(panel).getByLabelText('messages.settings.history'), { target: { value: 'ALL' } });
    await waitFor(() => expect(messagesApi.update).toHaveBeenCalledWith(6, { historyVisibility: 'ALL' }));
    fireEvent.change(within(panel).getByLabelText('messages.settings.whoCanAdd'), { target: { value: 'MEMBERS' } });
    await waitFor(() => expect(messagesApi.update).toHaveBeenCalledWith(6, { whoCanAdd: 'MEMBERS' }));
    fireEvent.click(within(panel).getByLabelText('messages.details.muted'));
    await waitFor(() => expect(messagesApi.update).toHaveBeenCalledWith(6, { muted: true }));

    fireEvent.click(within(panel).getByRole('button', { name: 'messages.details.leave' }));
    await waitFor(() => expect(messagesApi.removeMember).toHaveBeenCalledWith(6, 1));
  });

  test('adds people from the contacts', async () => {
    messagesApi.addMembers.mockResolvedValue(group);
    messagesApi.contacts.mockResolvedValue([{ id: 11, name: 'Filip', email: 'f@example.com', hasAvatar: false, messaging: true }]);
    const messenger = fakeMessenger();
    const panel = await openDetails(messenger, 6);

    fireEvent.click(within(panel).getByRole('button', { name: 'messages.details.addPeople' }));
    fireEvent.click(await screen.findByRole('checkbox', { name: /Filip/ }));
    fireEvent.click(screen.getByRole('button', { name: 'messages.details.add' }));

    await waitFor(() => expect(messagesApi.addMembers).toHaveBeenCalledWith(6, [11]));
    expect(messenger.forgetDirectory).toHaveBeenCalledWith(6);
  });

  test('verifies a person by their security code', async () => {
    const messenger = fakeMessenger();
    const panel = await openDetails(messenger, 5);

    fireEvent.click(within(panel).getByRole('button', { name: 'messages.details.verify' }));
    const code = await screen.findByLabelText('messages.verify.number');
    expect(within(code).getAllByText('12345')).toHaveLength(12);
    fireEvent.click(screen.getByRole('button', { name: 'messages.verify.mark' }));
    await waitFor(() => expect(messenger.setVerified).toHaveBeenCalledWith(2, 'key', true));
    expect(await screen.findByText('messages.verify.verified')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'messages.close' }));
    expect(screen.queryByLabelText('messages.verify.number')).not.toBeInTheDocument();
  });

  test('explains when there is no security code yet', async () => {
    const panel = await openDetails(fakeMessenger({ verification: jest.fn(async () => null) }), 5);
    fireEvent.click(within(panel).getByRole('button', { name: 'messages.details.verify' }));
    expect(await screen.findByText('messages.verify.unavailable')).toBeInTheDocument();
  });

  test('blocks the other person of a direct conversation, and closes', async () => {
    messagesApi.block.mockResolvedValue();
    const panel = await openDetails(fakeMessenger(), 5);
    expect(within(panel).queryByRole('button', { name: 'messages.details.leave' })).not.toBeInTheDocument();
    fireEvent.click(within(panel).getByRole('button', { name: 'messages.details.block:Bartek' }));
    await waitFor(() => expect(messagesApi.block).toHaveBeenCalledWith(2));
  });

  test('closes, and a failed action says so', async () => {
    messagesApi.update.mockRejectedValue(new Error(''));
    const panel = await openDetails(fakeMessenger(), 5);
    fireEvent.click(within(panel).getByLabelText('messages.details.pinned'));
    expect(await within(panel).findByRole('alert')).toHaveTextContent('messages.errors.generic');
    fireEvent.click(within(panel).getByRole('button', { name: 'messages.close' }));
    expect(screen.queryByRole('complementary', { name: 'messages.details.title' })).not.toBeInTheDocument();
  });
});

describe('starting a conversation', () => {
  test('a direct conversation with a contact, whose name others cannot pick when they lack messages', async () => {
    messagesApi.create.mockResolvedValue(direct);
    renderMessages(fakeMessenger());
    fireEvent.click(await screen.findByRole('button', { name: 'messages.list.new' }));

    fireEvent.click(screen.getByRole('button', { name: 'messages.new.start' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('messages.new.pickSomeone');
    expect(await screen.findByRole('radio', { name: /Celina/ })).toBeDisabled();
    fireEvent.click(screen.getByRole('radio', { name: /Bartek/ }));
    fireEvent.click(screen.getByRole('button', { name: 'messages.new.start' }));

    await waitFor(() => expect(messagesApi.create).toHaveBeenCalledWith({ kind: 'DIRECT', userIds: [2] }));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'messages.new.start' })).not.toBeInTheDocument());
  });

  test('a named group with someone found by email', async () => {
    messagesApi.create.mockResolvedValue(group);
    messagesApi.lookup.mockResolvedValue({ id: 12, name: 'Gosia', email: 'g@example.com', hasAvatar: false, messaging: true });
    const messenger = fakeMessenger();
    renderMessages(messenger);
    fireEvent.click(await screen.findByRole('button', { name: 'messages.list.new' }));

    fireEvent.click(screen.getByRole('button', { name: 'messages.new.group' }));
    fireEvent.change(screen.getByLabelText('messages.new.name'), { target: { value: 'Launch' } });
    fireEvent.change(screen.getByLabelText('messages.settings.history'), { target: { value: 'DAYS_30' } });
    fireEvent.change(screen.getByLabelText('messages.new.byEmail'), { target: { value: 'g@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: 'messages.new.find' }));
    expect(await screen.findByRole('checkbox', { name: /Gosia/ })).toBeChecked();
    fireEvent.change(screen.getByLabelText('messages.new.filter'), { target: { value: 'bar' } });
    fireEvent.click(screen.getByRole('checkbox', { name: /Bartek/ }));
    fireEvent.click(screen.getByRole('button', { name: 'messages.new.start' }));

    await waitFor(() => expect(messagesApi.create).toHaveBeenCalledWith(
      { kind: 'GROUP', userIds: [12, 2], historyVisibility: 'DAYS_30' }));
    expect(messenger.rename).toHaveBeenCalledWith(group, 'Launch');
  });

  test('an address nobody uses is reported, and cancelling closes the dialog', async () => {
    messagesApi.lookup.mockRejectedValue(new Error(''));
    renderMessages(fakeMessenger());
    fireEvent.click(await screen.findByRole('button', { name: 'messages.list.new' }));

    fireEvent.change(screen.getByLabelText('messages.new.byEmail'), { target: { value: 'nobody@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: 'messages.new.find' }));
    expect(await screen.findByText('messages.new.notFound')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'messages.cancel' }));
    expect(screen.queryByRole('button', { name: 'messages.new.find' })).not.toBeInTheDocument();
  });

  test('pressing Enter in the address field looks the person up and does not start the conversation', async () => {
    messagesApi.lookup.mockResolvedValue({ id: 12, name: 'Gosia', email: 'g@example.com', hasAvatar: false, messaging: true });
    renderMessages(fakeMessenger());
    fireEvent.click(await screen.findByRole('button', { name: 'messages.list.new' }));

    const field = screen.getByLabelText('messages.new.byEmail');
    fireEvent.change(field, { target: { value: 'g@example.com' } });
    fireEvent.keyDown(field, { key: 'Enter' });

    expect(await screen.findByRole('radio', { name: /Gosia/ })).toBeChecked();
    expect(messagesApi.lookup).toHaveBeenCalledWith('g@example.com');
    expect(messagesApi.create).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'messages.new.start' })).toBeInTheDocument();
  });

  test('the dialogs that pick people hold no form inside another form, which a browser submits as a page load', async () => {
    renderMessages(fakeMessenger());
    fireEvent.click(await screen.findByRole('button', { name: 'messages.list.new' }));

    await screen.findByLabelText('messages.new.byEmail');

    expect(document.querySelectorAll('form form')).toHaveLength(0);
  });

  test('a conversation that needs a commit is settled in the background, without opening it or sending', async () => {
    const waiting = conversation(6, 'GROUP', [ania, bartek], { needsCommit: true });
    messagesApi.list.mockResolvedValue([direct, waiting]);
    const messenger = fakeMessenger({
      settle: jest.fn(async () => ({ outcome: 'synced', items: [], cursor: 3 })),
    });
    renderMessages(messenger);

    await waitFor(() => expect(messenger.settle).toHaveBeenCalledTimes(1));
    expect(messenger.settle).toHaveBeenCalledWith(waiting);
    expect(messenger.send).not.toHaveBeenCalled();
    await waitFor(() => expect(messagesApi.list).toHaveBeenCalledTimes(2));
    expect(messenger.settle).toHaveBeenCalledTimes(1);
  });

  test('says when there is nobody to pick', async () => {
    messagesApi.contacts.mockResolvedValue([]);
    renderMessages(fakeMessenger());
    fireEvent.click(await screen.findByRole('button', { name: 'messages.list.new' }));
    expect(await screen.findByText('messages.new.noContacts')).toBeInTheDocument();
  });
});
