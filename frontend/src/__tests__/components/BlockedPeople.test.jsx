import { fireEvent, render, screen, waitFor } from '../../test-utils/rtl';
import BlockedPeople from '../../components/devices/BlockedPeople';
import { messagesApi } from '../../services/messagesApi';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key) => key,
    i18n: { language: 'en' },
  }),
}));

jest.mock('../../services/messagesApi', () => ({
  messagesApi: { blocks: jest.fn(), unblock: jest.fn(), contacts: jest.fn() },
}));

const ola = { userId: 4, name: 'Ola', createdAt: '2026-12-01T10:00:00Z' };
const piotr = { userId: 5, name: 'Piotr', createdAt: '2026-12-02T10:00:00Z' };

beforeEach(() => {
  jest.clearAllMocks();
});

test('shows nothing while nobody is blocked', async () => {
  messagesApi.blocks.mockResolvedValue([]);
  const { container } = render(<BlockedPeople enabled />);

  await waitFor(() => expect(messagesApi.blocks).toHaveBeenCalled());
  expect(container).toBeEmptyDOMElement();
});

test('does not ask the server while messaging is off', () => {
  render(<BlockedPeople enabled={false} />);

  expect(messagesApi.blocks).not.toHaveBeenCalled();
});

test('lists blocked people and unblocks one, leaving the rest', async () => {
  messagesApi.blocks.mockResolvedValue([ola, piotr]);
  messagesApi.unblock.mockResolvedValue(undefined);
  render(<BlockedPeople enabled />);

  const row = (await screen.findByText('Ola')).closest('li');
  expect(screen.getByRole('heading', { name: 'devices.blocked.title' })).toBeInTheDocument();
  fireEvent.click(row.querySelector('button'));

  await waitFor(() => expect(screen.queryByText('Ola')).not.toBeInTheDocument());
  expect(messagesApi.unblock).toHaveBeenCalledWith(4);
  expect(screen.getByText('Piotr')).toBeInTheDocument();
});

test('keeps the person listed and says so when unblocking fails', async () => {
  messagesApi.blocks.mockResolvedValue([ola]);
  messagesApi.unblock.mockRejectedValue(new Error(''));
  render(<BlockedPeople enabled />);

  fireEvent.click(await screen.findByRole('button', { name: 'devices.blocked.unblock' }));

  expect(await screen.findByRole('alert')).toHaveTextContent('devices.blocked.error');
  expect(screen.getByText('Ola')).toBeInTheDocument();
});
