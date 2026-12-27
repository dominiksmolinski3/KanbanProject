import { apiError } from './apiError';
import { deleteChecked, getJson, patchJson, readVoid } from './http';
import type { Id, User, WipStatus } from '../types/api';

const USERS = '/api/users';

export const fetchUsers = () => getJson<User[]>(USERS);

export const fetchUser = (userId: Id) => getJson<User>(`${USERS}/${userId}`);

export const deleteUser = (userId: Id, currentPassword: string) =>
  deleteChecked(`${USERS}/${userId}`, { currentPassword });

export const uploadUserAvatar = async (userId: Id, file: Blob) => {
  const formData = new FormData();
  formData.append('file', file);
  const response = await fetch(`${USERS}/${userId}/avatar`, {
    method: 'POST',
    body: formData,
  });
  return readVoid(response);
};

export const getUserAvatar = async (userId: Id) => {
  const response = await fetch(`${USERS}/${userId}/avatar`, {
    headers: { 'Accept': 'image/*, application/json' }
  });
  if (response.status === 404) return null;
  if (!response.ok) throw await apiError(response);
  return URL.createObjectURL(await response.blob());
};

export const getUserWipStatus = (userId: Id) => getJson<WipStatus>(`${USERS}/${userId}/wip-status`);

export const updateUserWipLimit = (userId: Id, wipLimit: number | string | null) =>
  patchJson<User>(`${USERS}/${userId}/wip-limit`, wipLimit === null ? null : parseInt(String(wipLimit), 10));

export const updateUserLocale = (userId: Id, locale: string) => patchJson<User>(`${USERS}/${userId}`, { locale });
