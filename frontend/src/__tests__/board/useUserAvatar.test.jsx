import { act, renderHook } from '@testing-library/react';
import useUserAvatar, { clearAvatarCache } from '../../board/useUserAvatar';
import { getUserAvatar } from '../../services/api';

jest.mock('../../services/api', () => ({ getUserAvatar: jest.fn() }));

const busy = () => Object.assign(new Error('busy'), { status: 503 });
const settle = (ms = 0) => act(async () => { await jest.advanceTimersByTimeAsync(ms); });

describe('useUserAvatar', () => {
  beforeEach(() => {
    global.URL.revokeObjectURL = jest.fn();
    jest.useFakeTimers();
    getUserAvatar.mockReset();
    clearAvatarCache();
  });

  afterEach(() => jest.useRealTimers());

  test('asks once for an account, however many places show it', async () => {
    getUserAvatar.mockResolvedValue('blob:ada');

    const first = renderHook(() => useUserAvatar(1, true));
    const second = renderHook(() => useUserAvatar(1, true));
    await settle();

    expect(first.result.current).toBe('blob:ada');
    expect(second.result.current).toBe('blob:ada');
    expect(getUserAvatar).toHaveBeenCalledTimes(1);
  });

  test('shows the avatar once a busy server lets it through', async () => {
    getUserAvatar.mockRejectedValueOnce(busy()).mockResolvedValueOnce('blob:ada');

    const { result } = renderHook(() => useUserAvatar(1, true));
    await settle();
    expect(result.current).toBeNull();

    await settle(1000);
    expect(result.current).toBe('blob:ada');
  });

  test('a load that failed for good is not remembered', async () => {
    getUserAvatar.mockRejectedValue(busy());
    const first = renderHook(() => useUserAvatar(1, true));
    await settle(3000);
    expect(first.result.current).toBeNull();
    const asked = getUserAvatar.mock.calls.length;
    expect(asked).toBe(3);

    getUserAvatar.mockResolvedValue('blob:ada');
    const second = renderHook(() => useUserAvatar(1, true));
    await settle();

    expect(second.result.current).toBe('blob:ada');
    expect(getUserAvatar).toHaveBeenCalledTimes(asked + 1);
  });

  test('an account with no avatar is remembered and not asked for again', async () => {
    getUserAvatar.mockResolvedValue(null);
    renderHook(() => useUserAvatar(1));
    await settle();

    const { result } = renderHook(() => useUserAvatar(1));
    await settle();

    expect(result.current).toBeNull();
    expect(getUserAvatar).toHaveBeenCalledTimes(1);
  });
});
