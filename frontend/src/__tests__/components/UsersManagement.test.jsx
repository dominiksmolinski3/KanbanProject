import React from 'react';
import { render, screen, fireEvent, waitFor, act, within } from '../../test-utils/rtl';
import '@testing-library/jest-dom';
import { toast } from 'react-toastify';
import UsersManagement from '../../components/UsersManagement';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key) => key }),
}));
jest.mock('react-toastify', () => ({
  toast: { error: jest.fn(), info: jest.fn(), warning: jest.fn() },
}));
const mockLogout = jest.fn(() => Promise.resolve());
jest.mock('../../context/AuthContext', () => ({
  useAuth: () => ({ user: { id: 1 }, logout: mockLogout }),
}));
jest.mock('../../components/BoardMembers', () => () => <div>BoardMembers</div>);
jest.mock('../../components/Invitations', () => () => <div>Invitations</div>);

const USERS = [
  { id: 1, name: 'Ada Lovelace', email: 'ada@example.com' },
  { id: 2, name: 'Bob Marsh', email: 'bob@example.com' },
];

const jsonResponse = (body, ok = true) => ({
  ok, status: ok ? 200 : 500, json: async () => body, text: async () => JSON.stringify(body),
});
const blobResponse = (ok = true) => ({ ok, status: ok ? 200 : 404, blob: async () => new Blob(['x']) });

describe('UsersManagement', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    global.URL.createObjectURL = jest.fn(() => 'blob:mock-url');
    global.URL.revokeObjectURL = jest.fn();
    jest.spyOn(console, 'warn').mockImplementation(() => {});
  });

  test('loads the roster and fetches each avatar', async () => {
    global.fetch = jest.fn((url) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse());
      throw new Error(`unexpected fetch ${url}`);
    });

    render(<UsersManagement />);

    await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());
    expect(screen.getByText('Bob Marsh')).toBeInTheDocument();
    expect(screen.getByText('BoardMembers')).toBeInTheDocument();
    expect(screen.getByText('Invitations')).toBeInTheDocument();
    expect(global.fetch).toHaveBeenCalledWith('/api/users/1/avatar', expect.any(Object));
  });

  test('an account the server says has no avatar is not asked for one', async () => {
    global.fetch = jest.fn((url) => {
      if (url === '/api/users') {
        return Promise.resolve(jsonResponse([{ ...USERS[0], hasAvatar: true }, { ...USERS[1], hasAvatar: false }]));
      }
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse());
      throw new Error(`unexpected fetch ${url}`);
    });

    render(<UsersManagement />);

    await waitFor(() => expect(global.fetch).toHaveBeenCalledWith('/api/users/1/avatar', expect.any(Object)));
    await act(async () => {});
    expect(global.fetch).not.toHaveBeenCalledWith('/api/users/2/avatar', expect.any(Object));
  });

  test('a failed roster load reports the error and shows nobody', async () => {
    global.fetch = jest.fn(() => Promise.resolve({ ok: false }));

    render(<UsersManagement />);

    await waitFor(() => expect(toast.error).toHaveBeenCalledWith('usersManagement.messages.loadError'));
    expect(screen.queryByText('Ada Lovelace')).not.toBeInTheDocument();
  });

  const openDeleteDialog = async () => {
    render(<UsersManagement />);
    await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());
    fireEvent.click(screen.getAllByTitle('usersManagement.buttons.delete')[0]);
    return within(await screen.findByRole('dialog'));
  };

  const confirmWith = (dialog, password) => {
    fireEvent.change(dialog.getByLabelText('account.password.currentLabel'), { target: { value: password } });
    fireEvent.click(dialog.getByRole('button', { name: 'usersManagement.buttons.delete' }));
  };

  test('deleting an account: the button asks for the password first, and cancelling sends no request', async () => {
    global.fetch = jest.fn((url) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse(false));
      throw new Error(`unexpected fetch ${url}`);
    });

    const dialog = await openDeleteDialog();
    expect(dialog.getByText('usersManagement.messages.deleteConfirm')).toBeInTheDocument();
    global.fetch.mockClear();

    fireEvent.click(dialog.getByRole('button', { name: 'account.email.cancel' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(global.fetch).not.toHaveBeenCalled();
    expect(screen.getByText('Ada Lovelace')).toBeInTheDocument();
  });

  test('deleting an account: confirming sends the password, removes them from the list and signs out', async () => {
    global.fetch = jest.fn((url, options) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse(false));
      if (url === '/api/users/1' && options?.method === 'DELETE') return Promise.resolve({ ok: true, status: 204 });
      throw new Error(`unexpected fetch ${url}`);
    });

    confirmWith(await openDeleteDialog(), 'the-password');

    await waitFor(() => expect(mockLogout).toHaveBeenCalledTimes(1));
    expect(global.fetch).toHaveBeenCalledWith('/api/users/1', {
      method: 'DELETE',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ currentPassword: 'the-password' }),
    });
    expect(screen.queryByText('Ada Lovelace')).not.toBeInTheDocument();
    expect(screen.getByText('Bob Marsh')).toBeInTheDocument();
  });

  test('deleting an account: a wrong password says so, keeps the dialog open and signs nobody out', async () => {
    global.fetch = jest.fn((url, options) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse(false));
      if (url === '/api/users/1' && options?.method === 'DELETE') {
        return Promise.resolve({
          ok: false, status: 400, json: async () => ({ code: 'WRONG_PASSWORD', message: 'The current password is not correct' }),
        });
      }
      throw new Error(`unexpected fetch ${url}`);
    });

    confirmWith(await openDeleteDialog(), 'not-the-password');

    await waitFor(() => expect(toast.error).toHaveBeenCalledWith('account.errors.wrongPassword'));
    expect(mockLogout).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText('Ada Lovelace')).toBeInTheDocument();
  });

  test('avatar upload: a file over the 1 MB server cap is rejected client-side', async () => {
    global.fetch = jest.fn((url) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse(false));
      throw new Error(`unexpected fetch ${url}`);
    });

    render(<UsersManagement />);
    await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());
    global.fetch.mockClear();

    const bigFile = new File([new ArrayBuffer(1024 * 1024 + 1)], 'big.png', { type: 'image/png' });
    const input = document.getElementById('avatar-input-1');
    fireEvent.change(input, { target: { files: [bigFile] } });

    await waitFor(() => expect(toast.info).toHaveBeenCalledWith('usersManagement.messages.fileTooLarge'));
    expect(global.fetch).not.toHaveBeenCalled();
  });

  test('avatar upload: an unsupported type is rejected client-side', async () => {
    global.fetch = jest.fn((url) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse(false));
      throw new Error(`unexpected fetch ${url}`);
    });

    render(<UsersManagement />);
    await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());
    global.fetch.mockClear();

    const badFile = new File(['x'], 'file.bmp', { type: 'image/bmp' });
    const input = document.getElementById('avatar-input-1');
    fireEvent.change(input, { target: { files: [badFile] } });

    await waitFor(() => expect(toast.info).toHaveBeenCalledWith('usersManagement.messages.fileTypeError'));
    expect(global.fetch).not.toHaveBeenCalled();
  });

  test('avatar upload: a valid file posts, then refetches the avatar and confirms', async () => {
    global.fetch = jest.fn((url, options) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (url === '/api/users/1/avatar' && options?.method === 'POST') {
        return Promise.resolve({ ok: true, text: async () => '' });
      }
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse(true));
      throw new Error(`unexpected fetch ${url}`);
    });

    render(<UsersManagement />);
    await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());

    const goodFile = new File(['x'], 'me.png', { type: 'image/png' });
    const input = document.getElementById('avatar-input-1');
    fireEvent.change(input, { target: { files: [goodFile] } });

    await waitFor(() => expect(toast.info).toHaveBeenCalledWith('usersManagement.messages.avatarUpdated'));
  });

  const refuseUpload = async (body) => {
    global.fetch = jest.fn((url, options) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (url === '/api/users/1/avatar' && options?.method === 'POST') {
        return Promise.resolve({ ok: false, status: 413, text: async () => body });
      }
      if (String(url).includes('/avatar')) return Promise.resolve(blobResponse(false));
      throw new Error(`unexpected fetch ${url}`);
    });
    jest.spyOn(console, 'error').mockImplementation(() => {});

    render(<UsersManagement />);
    await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());

    const goodFile = new File(['x'], 'me.png', { type: 'image/png' });
    fireEvent.change(document.getElementById('avatar-input-1'), { target: { files: [goodFile] } });
  };

  test('avatar upload: a server refusal warns with the sentence the server sent', async () => {
    await refuseUpload(JSON.stringify({ code: 'SOMETHING_NEW', message: 'That picture is too large' }));

    await waitFor(() =>
      expect(toast.warning).toHaveBeenCalledWith('usersManagement.messages.avatarError That picture is too large')
    );
  });

  test('avatar upload: a refusal whose body is not JSON is never shown as that body', async () => {
    await refuseUpload('<html>502 Bad Gateway</html>');

    await waitFor(() => expect(toast.warning).toHaveBeenCalled());
    expect(toast.warning.mock.calls[0][0]).not.toContain('502');
    expect(toast.warning.mock.calls[0][0]).not.toContain('<html>');
  });

  test('avatar upload: a good picture whose fresh copy never turns up still confirms, and keeps the old one', async () => {
    jest.useFakeTimers();
    global.fetch = jest.fn((url, options) => {
      if (url === '/api/users') return Promise.resolve(jsonResponse(USERS));
      if (url === '/api/users/1/avatar' && options?.method === 'POST') {
        return Promise.resolve({ ok: true, text: async () => '' });
      }
      if (String(url).includes('/avatar')) return Promise.resolve(jsonResponse({}, false));
      throw new Error(`unexpected fetch ${url}`);
    });
    render(<UsersManagement />);
    await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());
    const avatarGets = () => global.fetch.mock.calls.filter(([url, options]) => String(url).includes('/avatar') && !options?.method).length;
    const before = avatarGets();

    fireEvent.change(document.getElementById('avatar-input-1'), { target: { files: [new File(['x'], 'me.png', { type: 'image/png' })] } });
    await act(async () => { await jest.advanceTimersByTimeAsync(3000); });

    expect(avatarGets() - before).toBe(3);
    expect(toast.info).toHaveBeenCalledWith('usersManagement.messages.avatarUpdated');
    jest.useRealTimers();
  });
});
