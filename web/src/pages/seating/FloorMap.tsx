import { useEffect, useId, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react';
import { Button, Menu, MenuItem, MenuTrigger, Popover } from 'react-aria-components';
import type { SeatingTable, VenueItem } from '../../api/generated/model';
import { gridCell, isArrowKey, nudge, snap, tableFootprint, VENUE_ITEM_KINDS, type ArrowKey } from '../../api/seating';
import { rowButton, secondaryButton } from '../../components/buttons';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { menuItem, popover } from './GuestChip';
import type { ReleasePause } from './seatingContext';
import { useTableLabels } from './tableLabels';

/** Pixels per plan unit on screen: tables 200 units apart are 120 px apart. */
export const MAP_SCALE = 0.6;
/** Margin around the map's content, in plan units. */
const MAP_PAD = 40;
/** A pointer that moved less than this (px) pressed the node; it didn't drag it. */
const DRAG_THRESHOLD = 4;

type VenueKind = (typeof VENUE_ITEM_KINDS)[number];
type Position = { posX: number; posY: number };
type MapNode = { key: string; kind: 'table'; table: SeatingTable } | { key: string; kind: 'item'; item: VenueItem };

const nodeSize = (node: MapNode) => (node.kind === 'table' ? tableFootprint(node.table.shape, node.table.capacity) : { width: node.item.width, height: node.item.height });
const nodePosition = (node: MapNode): Position => (node.kind === 'table' ? node.table : node.item);

/** The client's copy of each kind's default size (the server's `VenueItemKind`), to centre a new item. */
const VENUE_DEFAULT_SIZE: Record<VenueKind, { width: number; height: number }> = {
  DANCE_FLOOR: { width: 400, height: 400 },
  STAGE: { width: 400, height: 150 },
  BAR: { width: 300, height: 100 },
  ENTRANCE: { width: 200, height: 50 },
};

export interface FloorMapEditing {
  /** Saves a table's or an item's new position; the page updates the plan optimistically. */
  moveTable: (table: SeatingTable, position: Position) => Promise<void>;
  moveItem: (item: VenueItem, position: Position) => Promise<void>;
  addItem: (kind: VenueKind, position: Position) => void;
  editItem: (item: VenueItem) => void;
  deleteItem: (item: VenueItem) => void;
  editTable: (table: SeatingTable) => void;
  deleteTable: (table: SeatingTable) => void;
  /** Pauses the plan's polling while a node is dragged or has an unsaved keyboard move (UX.md §4). */
  pause: () => ReleasePause;
  canAddItem: boolean;
}

/**
 * The floor map (UX.md §6.10, D-99, SEAT-15…17): venue items drawn behind the tables, every table
 * with its number as the large label and its name and seats under it (D-98). A picture of the
 * hall, so it is never mirrored in RTL (`dir="ltr"`; each node's text follows the language).
 *
 * With `editing`: tables and items are dragged with the pointer and snap to the 20-unit grid; the
 * keyboard alternative is Tab to a node, the arrow keys (Shift: 10 steps), Enter or leaving it to
 * save, Escape to cancel, each move announced; the selected node's panel has move buttons (the
 * single-pointer alternative, 2.5.7) and its actions. Without it (VIEWERs, print) it only draws.
 */
export function FloorMap({
  tables,
  venueItems,
  editing,
  scale = MAP_SCALE,
  label,
}: {
  tables: readonly SeatingTable[];
  venueItems: readonly VenueItem[];
  editing?: FloorMapEditing | undefined;
  scale?: number;
  label: string;
}) {
  const { t, direction } = useI18n();
  const labels = useTableLabels();
  const announce = useAnnounce();
  const instructionsId = useId();
  const scroller = useRef<HTMLDivElement>(null);
  const [drafts, setDrafts] = useState<ReadonlyMap<string, Position>>(new Map());
  const [dragging, setDragging] = useState<string>();
  const [selected, setSelected] = useState<string>();
  const drag = useRef<{ key: string; pointerX: number; pointerY: number; start: Position; last: Position | undefined; moved: boolean } | undefined>(undefined);

  const nodes: MapNode[] = [
    ...venueItems.map((item): MapNode => ({ key: `item:${item.id}`, kind: 'item', item })),
    ...tables.map((table): MapNode => ({ key: `table:${table.id}`, kind: 'table', table })),
  ];
  const positionOf = (node: MapNode) => drafts.get(node.key) ?? nodePosition(node);

  const pause = editing?.pause;
  const holding = drafts.size > 0 || dragging !== undefined;
  useEffect(() => (holding && pause !== undefined ? pause() : undefined), [holding, pause]);

  const nodeName = (node: MapNode) => (node.kind === 'table' ? labels.label(node.table) : itemName(node.item));
  const itemName = (item: VenueItem) => item.label ?? t(`seating.venue.kind.${item.kind}`);

  const setDraft = (key: string, position: Position | undefined) => {
    setDrafts((current) => {
      const next = new Map(current);
      if (position === undefined) next.delete(key);
      else next.set(key, position);
      return next;
    });
  };

  /** Saves a position; the page runs one node's saves in turn, so quick moves don't collide. */
  const persist = (node: MapNode, position: Position): Promise<void> =>
    editing === undefined ? Promise.resolve() : node.kind === 'table' ? editing.moveTable(node.table, position) : editing.moveItem(node.item, position);

  // Nodes whose unsaved move is being saved: Enter then a quick Tab away must not save it twice.
  const committing = useRef(new Set<string>());
  const commit = async (node: MapNode, position: Position | undefined) => {
    if (editing === undefined || position === undefined || committing.current.has(node.key)) return;
    const from = nodePosition(node);
    if (position.posX === from.posX && position.posY === from.posY) {
      setDraft(node.key, undefined);
      return;
    }
    committing.current.add(node.key);
    try {
      await persist(node, position);
    } finally {
      committing.current.delete(node.key);
      setDraft(node.key, undefined);
    }
  };

  const announceMove = (node: MapNode, position: Position) => {
    const cell = gridCell(position);
    announce(t('seating.map.moved', { item: nodeName(node), row: cell.row, column: cell.column }));
  };

  const onKeyDown = (node: MapNode, event: KeyboardEvent) => {
    if (isArrowKey(event.key)) {
      event.preventDefault();
      const next = nudge(positionOf(node), event.key, event.shiftKey);
      setDraft(node.key, next);
      announceMove(node, next);
    } else if (event.key === 'Enter' && drafts.has(node.key)) {
      event.preventDefault();
      void commit(node, drafts.get(node.key));
    } else if (event.key === 'Escape' && drafts.has(node.key)) {
      event.preventDefault();
      event.stopPropagation();
      setDraft(node.key, undefined);
      announce(t('seating.map.moveCancelled', { item: nodeName(node) }));
    }
  };

  const onPointerDown = (node: MapNode, event: PointerEvent<HTMLElement>) => {
    if (event.button !== 0) return;
    event.currentTarget.setPointerCapture(event.pointerId);
    drag.current = { key: node.key, pointerX: event.clientX, pointerY: event.clientY, start: positionOf(node), last: undefined, moved: false };
  };
  const onPointerMove = (node: MapNode, event: PointerEvent<HTMLElement>) => {
    const state = drag.current;
    if (state?.key !== node.key) return;
    const dx = event.clientX - state.pointerX;
    const dy = event.clientY - state.pointerY;
    if (!state.moved && Math.hypot(dx, dy) < DRAG_THRESHOLD) return;
    if (!state.moved) {
      state.moved = true;
      setDragging(node.key);
    }
    state.last = { posX: snap(state.start.posX + dx / scale), posY: snap(state.start.posY + dy / scale) };
    setDraft(node.key, state.last);
  };
  const onPointerUp = (node: MapNode) => {
    const state = drag.current;
    drag.current = undefined;
    if (state?.key !== node.key) return;
    setSelected(node.key);
    if (state.moved) {
      setDragging(undefined);
      if (state.last !== undefined) announceMove(node, state.last);
      void commit(node, state.last);
    }
  };

  // The map's extent: everything visible from the origin (or the leftmost/topmost node), plus a margin.
  let minX = 0;
  let minY = 0;
  let maxX = 0;
  let maxY = 0;
  for (const node of nodes) {
    const position = positionOf(node);
    const size = nodeSize(node);
    minX = Math.min(minX, position.posX);
    minY = Math.min(minY, position.posY);
    maxX = Math.max(maxX, position.posX + size.width);
    maxY = Math.max(maxY, position.posY + size.height);
  }
  const originX = minX - MAP_PAD;
  const originY = minY - MAP_PAD;
  const px = (units: number) => `${String(Math.round(units * scale))}px`;

  const addItemAtCentre = (kind: VenueKind) => {
    if (editing === undefined) return;
    const element = scroller.current;
    const centreX = element === null ? 0 : (element.scrollLeft + element.clientWidth / 2) / scale + originX;
    const centreY = element === null ? 0 : (element.scrollTop + Math.min(element.clientHeight, (maxY - originY + MAP_PAD) * scale) / 2) / scale + originY;
    const size = VENUE_DEFAULT_SIZE[kind];
    editing.addItem(kind, { posX: snap(centreX - size.width / 2), posY: snap(centreY - size.height / 2) });
  };

  const selectedNode = nodes.find((node) => node.key === selected);

  return (
    <div className="flex flex-col gap-3">
      {editing !== undefined && (
        <div className="flex flex-wrap items-center gap-2">
          <MenuTrigger>
            <Button className={secondaryButton} isDisabled={!editing.canAddItem}>
              {t('seating.venue.add')}
            </Button>
            <Popover placement="bottom start" className={popover}>
              <Menu
                className="outline-none"
                aria-label={t('seating.venue.add')}
                onAction={(key) => {
                  const kind = VENUE_ITEM_KINDS.find((candidate) => candidate === key);
                  if (kind !== undefined) addItemAtCentre(kind);
                }}
              >
                {VENUE_ITEM_KINDS.map((kind) => (
                  <MenuItem key={kind} id={kind} className={menuItem}>
                    {t(`seating.venue.kind.${kind}`)}
                  </MenuItem>
                ))}
              </Menu>
            </Popover>
          </MenuTrigger>
          <p id={instructionsId} className="min-w-0 flex-1 text-sm text-fg-muted">
            {t('seating.map.instructions')}
          </p>
        </div>
      )}
      <div
        ref={scroller}
        role="region"
        aria-label={label}
        tabIndex={0}
        dir="ltr"
        data-view="map"
        className="overflow-auto rounded-md border border-line-strong bg-surface print:overflow-visible print:border-0 print:bg-canvas"
      >
        <div
          className="relative"
          style={{ width: px(maxX - originX + MAP_PAD), height: px(maxY - originY + MAP_PAD), minWidth: '100%' }}
        >
          {nodes.map((node) => {
            const position = positionOf(node);
            const size = nodeSize(node);
            const style = {
              left: px(position.posX - originX),
              top: px(position.posY - originY),
              width: px(size.width),
              height: px(size.height),
            };
            const isSelected = selected === node.key;
            const content =
              node.kind === 'table' ? (
                <TableNodeContent table={node.table} />
              ) : (
                <span className="truncate px-1 text-sm font-medium">
                  <bdi>{itemName(node.item)}</bdi>
                </span>
              );
            const shapeClass =
              node.kind === 'table'
                ? `z-10 border-2 border-fg bg-canvas ${node.table.shape === 'ROUND' ? 'rounded-full' : 'rounded-sm'}`
                : 'z-0 border-2 border-dashed border-line-strong bg-sunken';
            const common = `absolute flex flex-col items-center justify-center overflow-hidden text-center ${shapeClass}`;
            const accessibleName =
              node.kind === 'table'
                ? t('seating.map.tableLabel', { table: nodeName(node), taken: node.table.seatsTaken, capacity: node.table.capacity })
                : t('seating.map.itemLabel', { item: nodeName(node) });
            if (editing === undefined) {
              return (
                <div key={node.key} dir={direction} style={style} className={common} data-map-node={node.key}>
                  <span className="sr-only">{accessibleName}</span>
                  <span aria-hidden="true" className="flex max-w-full flex-col items-center">
                    {content}
                  </span>
                </div>
              );
            }
            return (
              <button
                key={node.key}
                type="button"
                dir={direction}
                style={style}
                aria-describedby={instructionsId}
                aria-pressed={isSelected}
                data-map-node={node.key}
                className={`${common} touch-none ${dragging === node.key ? 'cursor-grabbing opacity-80' : 'cursor-grab'} ${
                  isSelected ? 'outline-2 outline-offset-2 outline-focus' : ''
                }`}
                onClick={() => {
                  setSelected(node.key);
                }}
                onKeyDown={(event) => {
                  onKeyDown(node, event);
                }}
                onBlur={() => {
                  if (drafts.has(node.key) && dragging !== node.key) void commit(node, drafts.get(node.key));
                }}
                onPointerDown={(event) => {
                  onPointerDown(node, event);
                }}
                onPointerMove={(event) => {
                  onPointerMove(node, event);
                }}
                onPointerUp={() => {
                  onPointerUp(node);
                }}
                onPointerCancel={() => {
                  drag.current = undefined;
                  setDragging(undefined);
                  setDraft(node.key, undefined);
                }}
              >
                {/* The name comes from the content (not aria-label), so it includes the visible text (2.5.3). */}
                <span className="sr-only">{accessibleName}</span>
                <span aria-hidden="true" className="flex max-w-full flex-col items-center">
                  {content}
                </span>
              </button>
            );
          })}
        </div>
      </div>
      {editing !== undefined && selectedNode !== undefined && (
        <SelectedPanel
          name={nodeName(selectedNode)}
          onMove={(key) => {
            const next = nudge(positionOf(selectedNode), key, false);
            announceMove(selectedNode, next);
            void persist(selectedNode, next);
          }}
          onEdit={() => {
            if (selectedNode.kind === 'table') editing.editTable(selectedNode.table);
            else editing.editItem(selectedNode.item);
          }}
          onDelete={() => {
            if (selectedNode.kind === 'table') editing.deleteTable(selectedNode.table);
            else editing.deleteItem(selectedNode.item);
          }}
          isTable={selectedNode.kind === 'table'}
          onClose={() => {
            setSelected(undefined);
          }}
        />
      )}
    </div>
  );
}

/** A table on the map: its number large (D-98), the name and "7 / 10" under it, a heart for the couple's table. */
function TableNodeContent({ table }: { table: SeatingTable }) {
  const labels = useTableLabels();
  return (
    <>
      <span className="text-3xl leading-none font-bold" dir="ltr" data-table-number>
        {table.number}
      </span>
      {table.nameSource !== 'NUMBER' && (
        <span className="max-w-full truncate px-2 text-xs leading-tight font-semibold">
          <bdi>{labels.name(table)}</bdi>
        </span>
      )}
      <span className="text-xs" dir="ltr">
        {table.coupleTable && '♥ '}
        {table.seatsTaken} / {table.capacity}
      </span>
    </>
  );
}

function SelectedPanel({
  name,
  onMove,
  onEdit,
  onDelete,
  isTable,
  onClose,
}: {
  name: string;
  onMove: (key: ArrowKey) => void;
  onEdit: () => void;
  onDelete: () => void;
  isTable: boolean;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const headingId = useId();
  const moves: { key: ArrowKey; label: string; symbol: string }[] = [
    { key: 'ArrowUp', label: t('seating.map.moveUp', { item: name }), symbol: '↑' },
    { key: 'ArrowDown', label: t('seating.map.moveDown', { item: name }), symbol: '↓' },
    { key: 'ArrowLeft', label: t('seating.map.moveLeft', { item: name }), symbol: '←' },
    { key: 'ArrowRight', label: t('seating.map.moveRight', { item: name }), symbol: '→' },
  ];
  return (
    <section aria-labelledby={headingId} className="flex flex-wrap items-center gap-2 rounded-md border border-line-subtle bg-canvas p-2 print:hidden">
      <h3 id={headingId} className="min-w-0 flex-1 font-semibold">
        <bdi>{name}</bdi>
      </h3>
      {/* The map is never mirrored, so the arrows keep their physical direction in RTL too. */}
      <div className="flex gap-1" dir="ltr">
        {moves.map((move) => (
          <Button
            key={move.key}
            aria-label={move.label}
            onPress={() => {
              onMove(move.key);
            }}
            className={rowButton}
          >
            <span aria-hidden="true">{move.symbol}</span>
          </Button>
        ))}
      </div>
      <Button onPress={onEdit} className={rowButton}>
        {isTable ? t('seating.table.editEllipsis') : t('seating.venue.editEllipsis')}
      </Button>
      <Button onPress={onDelete} className={rowButton}>
        {isTable ? t('seating.table.deleteEllipsis') : t('seating.venue.deleteEllipsis')}
      </Button>
      <Button onPress={onClose} className={rowButton}>
        {t('seating.map.deselect')}
      </Button>
    </section>
  );
}
