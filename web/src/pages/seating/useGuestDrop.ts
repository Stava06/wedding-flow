import { useRef } from 'react';
import { isTextDropItem, useDrop } from 'react-aria-components';
import { GUEST_DRAG_TYPE } from './seatingContext';

/**
 * A drop target for guest chips (a table, or the unseated panel to unseat): React Aria `useDrop`.
 * Other drags (text, files) are refused. Keyboard users never drag: they use the chip's menu,
 * so no drop button is rendered.
 *
 * D-123: `only` is true when the drop was made with the "move only this guest" modifier. The chips
 * allow move, copy and link; React Aria narrows that to what the modifier keys pick (Option on
 * macOS → copy; Alt elsewhere → link), so any drop operation other than `move` means Alt was held.
 */
export function useGuestDrop<E extends HTMLElement>(onGuest: (guestId: string, only: boolean) => void, isDisabled: boolean) {
  const ref = useRef<E>(null);
  const { dropProps, isDropTarget } = useDrop({
    ref,
    isDisabled,
    hasDropButton: true,
    getDropOperation: (types, allowed) => {
      if (!types.has(GUEST_DRAG_TYPE)) return 'cancel';
      return allowed.find((operation) => operation === 'move') ?? allowed.find((operation) => operation === 'copy') ?? allowed.find((operation) => operation === 'link') ?? 'cancel';
    },
    onDrop: (event) => {
      const item = event.items.find((candidate) => isTextDropItem(candidate) && candidate.types.has(GUEST_DRAG_TYPE));
      if (item === undefined || !isTextDropItem(item)) return;
      const only = event.dropOperation !== 'move';
      void item.getText(GUEST_DRAG_TYPE).then((guestId) => {
        onGuest(guestId, only);
      });
    },
  });
  return { ref, dropProps, isDropTarget };
}
