import { useEffect, useRef, type RefObject } from 'react';

export function useOutsideClick(
  inside: RefObject<HTMLElement | null> | string,
  active: boolean,
  onOutside: () => void,
  ignore?: () => Element | null,
) {
  const latest = useRef({ onOutside, ignore });
  latest.current = { onOutside, ignore };

  useEffect(() => {
    if (!active) {
      return undefined;
    }
    const listener = (event: MouseEvent) => {
      const target = event.target as Element;
      const outside = typeof inside === 'string'
        ? !target.closest(inside)
        : Boolean(inside.current) && !inside.current!.contains(target);
      if (outside && target !== latest.current.ignore?.()) {
        latest.current.onOutside();
      }
    };
    document.addEventListener('mousedown', listener);
    return () => document.removeEventListener('mousedown', listener);
  }, [inside, active]);
}
