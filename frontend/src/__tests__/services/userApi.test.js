import { deleteUser, fetchUser, fetchUsers, getUserAvatar, getUserWipStatus, updateUserWipLimit, uploadUserAvatar } from '../../services/userApi';

global.fetch = jest.fn();
URL.createObjectURL = jest.fn().mockReturnValue('mock-blob-url');

beforeEach(() => {
  fetch.mockClear();
  URL.createObjectURL.mockClear();
});

test('uploadUserAvatar posts the file as multipart form data and resolves to nothing', async () => {
  fetch.mockResolvedValueOnce({ ok: true, status: 204 });
  const file = new Blob(['png'], { type: 'image/png' });

  await expect(uploadUserAvatar('123', file)).resolves.toBeUndefined();

  const [url, init] = fetch.mock.calls[0];
  expect(url).toBe('/api/users/123/avatar');
  expect(init.method).toBe('POST');
  expect(init.headers).toBeUndefined();
  expect(init.body).toBeInstanceOf(FormData);
  expect(init.body.get('file')).toBeInstanceOf(Blob);
});

test('uploadUserAvatar refuses a failed upload with an API error', async () => {
  fetch.mockResolvedValueOnce({ ok: false, status: 413, json: async () => ({}) });

  await expect(uploadUserAvatar('123', new Blob(['png']))).rejects.toMatchObject({ status: 413 });
});

test('updateUserWipLimit should update user WIP limit', async () => {
  const mockUser = { id: '123', name: 'Test User', wipLimit: 5 };
  
  fetch.mockResolvedValueOnce({
    ok: true,
    json: async () => mockUser
  });

  const result = await updateUserWipLimit('123', 5);

  expect(fetch).toHaveBeenCalledWith('/api/users/123/wip-limit', {
    method: 'PATCH',
    headers: {
      'Content-Type': 'application/json',
    },
    body: JSON.stringify(5),
  });
  expect(result).toEqual(mockUser);
});

test('getUserAvatar should return blob URL when successful', async () => {
  const mockBlob = new Blob(['mock image data'], { type: 'image/jpeg' });
  
  fetch.mockResolvedValueOnce({
    ok: true,
    blob: async () => mockBlob
  });

  const result = await getUserAvatar('123');

  expect(fetch).toHaveBeenCalledWith('/api/users/123/avatar', {
    headers: { 'Accept': 'image/*, application/json' }
  });
  expect(URL.createObjectURL).toHaveBeenCalledWith(mockBlob);
  expect(result).toBe('mock-blob-url');
});

test('getUserAvatar should return null for an account with no avatar', async () => {
  fetch.mockResolvedValueOnce({
    ok: false,
    status: 404
  });

  const result = await getUserAvatar('123');

  expect(fetch).toHaveBeenCalled();
  expect(result).toBeNull();
});

test('fetchUsers should return users when successful', async () => {
  const mockUsers = [
    { id: 'user1', name: 'John Doe', email: 'john@example.com' },
    { id: 'user2', name: 'Jane Smith', email: 'jane@example.com' }
  ];
    
  fetch.mockResolvedValueOnce({
    ok: true,
    json: async () => mockUsers
  });
  
  const result = await fetchUsers();
  
  expect(fetch).toHaveBeenCalledWith('/api/users');
  expect(result).toEqual(mockUsers);
});

test('fetchUser should return a specific user', async () => {
  const mockUser = { id: 'user1', name: 'John Doe', email: 'john@example.com' };
    
  fetch.mockResolvedValueOnce({
    ok: true,
    json: async () => mockUser
  });
  
  const result = await fetchUser('user1');
  
  expect(fetch).toHaveBeenCalledWith('/api/users/user1');
  expect(result).toEqual(mockUser);
});

test('deleteUser sends the current password with the delete', async () => {
  fetch.mockResolvedValueOnce({ ok: true, status: 204 });

  const result = await deleteUser('user1', 'the-password');

  expect(fetch).toHaveBeenCalledWith('/api/users/user1', {
    method: 'DELETE',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ currentPassword: 'the-password' }),
  });
  expect(result).toBe(true);
});

test('deleteUser rejects when the server refuses, carrying the code', async () => {
  fetch.mockResolvedValueOnce({
    ok: false,
    status: 400,
    json: async () => ({ code: 'WRONG_PASSWORD', message: 'The current password is not correct' }),
  });

  await expect(deleteUser('user1', 'nope')).rejects.toMatchObject({ code: 'WRONG_PASSWORD' });
});

test('updateUserWipLimit should handle non-numeric input', async () => {
  const mockUser = { id: 'user1', wipLimit: 5 };
    
  fetch.mockResolvedValueOnce({
    ok: true,
    json: async () => mockUser
  });
    
  const result = await updateUserWipLimit('user1', '5');
    
  expect(fetch).toHaveBeenCalledWith('/api/users/user1/wip-limit', {
    method: 'PATCH',
    headers: {
      'Content-Type': 'application/json',
    },
    body: JSON.stringify(5),
  });
  expect(result).toEqual(mockUser);
});

test('getUserWipStatus should return the WIP status record', async () => {
  const userId = 'user1';
  const mockStatus = { 
    userId: 1,
    wipLimit: 5,
    assignedCount: 3,
    withinLimit: true
  };
    
  fetch.mockResolvedValueOnce({
    ok: true,
    json: async () => mockStatus
  });
  
  const result = await getUserWipStatus(userId);
  
  expect(fetch).toHaveBeenCalledWith('/api/users/user1/wip-status');
  expect(result).toEqual(mockStatus);
});

test('updateUserWipLimit should handle error response', async () => {
  fetch.mockResolvedValueOnce({
    ok: false,
    status: 400
  });
    
  await expect(updateUserWipLimit('user1', 5)).rejects.toMatchObject({ status: 400 });
});

test('getUserWipStatus should handle response with status 400', async () => {
  fetch.mockResolvedValueOnce({
    ok: false,
    status: 400
  });
    
  await expect(getUserWipStatus('user1')).rejects.toMatchObject({ status: 400 });
});

test('getUserAvatar tells an avatar it could not read apart from one that is not there', async () => {
  fetch.mockResolvedValueOnce({ ok: false, status: 503, json: async () => ({}), text: async () => '{}' });
  await expect(getUserAvatar('user1')).rejects.toMatchObject({ status: 503 });

  fetch.mockRejectedValueOnce(new Error('Network error'));
  await expect(getUserAvatar('user1')).rejects.toThrow('Network error');
});

test('updateUserWipLimit sends null, not a number, to take the limit off', async () => {
  fetch.mockResolvedValueOnce({ ok: true, json: async () => ({ id: 123, wipLimit: null }) });

  await updateUserWipLimit('123', null);

  expect(fetch).toHaveBeenCalledWith('/api/users/123/wip-limit', {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: 'null',
  });
});
