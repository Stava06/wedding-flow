import { useRef } from 'react';
import { isTextDropItem, useDrop } from 'react-aria-components';
import { GUEST_DRAG_TYPE } from './seatingContext';

/**
 * A drop target for guest chips (a table, or the unseated panel to unseat): React Aria `useDrop`.
 * Other drags (text, files) are refused. Keyboard users never drag: they use the chip's menu,
 * so no drop button is rendered.
 */
export function useGuestDrop<E extends HTMLElement>(onGuest: (guestId: string) => void, isDisabled: boolean) {
  const ref = useRef<E>(null);
  const { dropProps, isDropTarget } = useDrop({
    ref,
    isDisabled,
    hasDropButton: true,
    getDropOperation: (types) => (types.has(GUEST_DRAG_TYPE) ? 'move' : 'cancel'),
    onDrop: (event) => {
      const item = event.items.find((candidate) => isTextDropItem(candidate) && candidate.types.has(GUEST_DRAG_TYPE));
      if (item === undefined || !isTextDropItem(item)) return;
      void item.getText(GUEST_DRAG_TYPE).then(onGuest);
    },
  });
  return { ref, dropProps, isDropTarget };
}
