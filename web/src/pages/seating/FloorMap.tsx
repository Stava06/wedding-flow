import { useEffect, useId, useRef, useState, type KeyboardEvent, type PointerEvent, type SyntheticEvent } from 'react';
import { Button, Menu, MenuItem, MenuTrigger, Popover } from 'react-aria-components';
import type { SeatingTable, VenueItem } from '../../api/generated/model';
import { fieldErrorMessage } from '../../api/problemMessages';
import {
  canRotate,
  drawnRotation,
  gridCell,
  isArrowKey,
  normalizeAngle,
  nudge,
  parseAngle,
  rotatedBounds,
  rotateStep,
  ROTATION_MAX,
  ROTATION_STEP,
  snap,
  tableFootprint,
  uprightLabelBox,
  VENUE_ITEM_KINDS,
  type ArrowKey,
} from '../../api/seating';
import { rowButton, secondaryButton } from '../../components/buttons';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { menuItem, popover } from './GuestChip';
import type { TableHighlight } from './relationColours';
import type { RelationGroup } from './relationGroups';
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
/** A change of a node on the map: a move, a turn (D-108), or both. */
export type Placement = Partial<Position> & { rotation?: number };
type MapNode = { key: string; kind: 'table'; table: SeatingTable } | { key: string; kind: 'item'; item: VenueItem };

const nodeSize = (node: MapNode) => (node.kind === 'table' ? tableFootprint(node.table.shape, node.table.capacity) : { width: node.item.width, height: node.item.height });
const nodePosition = (node: MapNode): Position => (node.kind === 'table' ? node.table : node.item);
/** The shape's kind for rotation: round tables are drawn unrotated (D-108). */
const nodeShape = (node: MapNode) => (node.kind === 'table' ? node.table.shape : 'ITEM');
const nodeRotation = (node: MapNode) => (node.kind === 'table' ? node.table.rotation : node.item.rotation);

/** The client's copy of each kind's default size (the server's `VenueItemKind`), to centre a new item. */
const VENUE_DEFAULT_SIZE: Record<VenueKind, { width: number; height: number }> = {
  DANCE_FLOOR: { width: 400, height: 400 },
  STAGE: { width: 400, height: 150 },
  BAR: { width: 300, height: 100 },
  ENTRANCE: { width: 200, height: 50 },
};

export interface FloorMapEditing {
  /** Saves a table's or an item's new position or angle; the page updates the plan optimistically. */
  moveTable: (table: SeatingTable, change: Placement) => Promise<void>;
  moveItem: (item: VenueItem, change: Placement) => Promise<void>;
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
 * A read-only map's marks on tables (the AI draft, D-115): a table the draft adds, one it removes,
 * one it gives more seats. Shown in text (and outline), not colour alone.
 */
export type TableMark = { kind: 'new' } | { kind: 'removed' } | { kind: 'enlarged'; from: number; to: number };

/**
 * The relation colours on the map (D-121): each table's seated groups named on hover (the shapes
 * are too small for dots), and while groups are highlighted a ring (with the count in the table's
 * name) or a dimmed table.
 */
export interface MapRelations {
  groups: (table: SeatingTable) => readonly RelationGroup[];
  label: (group: RelationGroup) => string;
  highlight: (table: SeatingTable) => TableHighlight | undefined;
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
 *
 * Rotation (D-108): rectangular tables and venue items turn about their centre; `[` and `]` turn
 * the focused node 15° left or right (saved at once and announced), and the panel has the same
 * buttons plus an exact angle. The shape turns, its label doesn't: the number and name are drawn
 * upright in the box `uprightLabelBox` gives. The node itself is rotated with a CSS transform, so
 * the hit area is the turned shape; the map's extent and the print fit use the turned shape's
 * bounding box (`rotatedBounds`). Positions still snap the unrotated top-left corner to the grid.
 */
export function FloorMap({
  tables,
  venueItems,
  editing,
  scale = MAP_SCALE,
  label,
  marks,
  relations,
}: {
  tables: readonly SeatingTable[];
  venueItems: readonly VenueItem[];
  editing?: FloorMapEditing | undefined;
  scale?: number;
  label: string;
  marks?: ReadonlyMap<string, TableMark> | undefined;
  relations?: MapRelations | undefined;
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
  // Angles asked for and not saved yet (D-108). Quick turns build on the last one asked for, not on
  // the plan, which a refetch after an earlier turn's save may briefly put back to an older angle.
  const turnsAsked = useRef(new Map<string, number>());
  const [turns, setTurns] = useState<ReadonlyMap<string, number>>(new Map());
  /** The angle drawn: the last one asked for while it is being saved, else the plan's. */
  const rotationOf = (node: MapNode) => turns.get(node.key) ?? nodeRotation(node);
  /** The same in an event handler, where a quick second turn must see the first before React renders. */
  const askedRotationOf = (node: MapNode) => turnsAsked.current.get(node.key) ?? rotationOf(node);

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
  const persist = (node: MapNode, change: Placement): Promise<void> =>
    editing === undefined ? Promise.resolve() : node.kind === 'table' ? editing.moveTable(node.table, change) : editing.moveItem(node.item, change);

  /** Turns a node to `angle` (D-108), saved at once and announced; a round table doesn't turn. */
  const rotate = (node: MapNode, angle: number) => {
    if (!canRotate(nodeShape(node))) {
      announce(t('seating.map.roundNoRotate', { item: nodeName(node) }));
      return;
    }
    const next = normalizeAngle(angle);
    announce(t('seating.map.rotated', { item: nodeName(node), angle: next }));
    if (next === normalizeAngle(askedRotationOf(node))) return;
    turnsAsked.current.set(node.key, next);
    setTurns(new Map(turnsAsked.current));
    void persist(node, { rotation: next }).finally(() => {
      if (turnsAsked.current.get(node.key) !== next) return;
      turnsAsked.current.delete(node.key);
      setTurns(new Map(turnsAsked.current));
    });
  };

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
    } else if ((event.key === '[' || event.key === ']') && !event.altKey && !event.ctrlKey && !event.metaKey) {
      event.preventDefault();
      rotate(node, rotateStep(askedRotationOf(node), event.key === '[' ? 'left' : 'right'));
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
    const bounds = rotatedBounds(positionOf(node), nodeSize(node), drawnRotation(nodeShape(node), rotationOf(node)));
    minX = Math.min(minX, bounds.minX);
    minY = Math.min(minY, bounds.minY);
    maxX = Math.max(maxX, bounds.maxX);
    maxY = Math.max(maxY, bounds.maxY);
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
  // The relation groups of the table being pointed at, focused or selected, named in a caption under
  // the map (D-121): the node's `title` only reaches a mouse, so keyboard and touch users read it here.
  const [pointed, setPointed] = useState<string>();
  const [focused, setFocused] = useState<string>();
  const peekKey = pointed ?? focused ?? selected;
  const peekNode = nodes.find((node) => node.key === peekKey);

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
            const angle = drawnRotation(nodeShape(node), rotationOf(node));
            const style = {
              left: px(position.posX - originX),
              top: px(position.posY - originY),
              width: px(size.width),
              height: px(size.height),
              ...(angle === 0 ? {} : { transform: `rotate(${String(angle)}deg)` }),
            };
            // The label stays upright (D-108): counter-rotated, in the turned shape's upright box.
            const labelBox = uprightLabelBox(size, angle);
            // Physical left/top on purpose: centring in the node, which RTL must not flip.
            const labelStyle = {
              left: '50%',
              top: '50%',
              width: px(labelBox.width),
              height: px(labelBox.height),
              transform: `translate(-50%, -50%)${angle === 0 ? '' : ` rotate(${String(-angle)}deg)`}`,
            };

            const isSelected = selected === node.key;
            const mark = node.kind === 'table' ? marks?.get(node.table.id) : undefined;
            const markText = mark === undefined ? undefined : markLabel(t, mark);
            const highlight = node.kind === 'table' ? relations?.highlight(node.table) : undefined;
            const content =
              node.kind === 'table' ? (
                <TableNodeContent table={node.table} mark={markText} />
              ) : (
                <span className="truncate px-1 text-sm font-medium">
                  <bdi>{itemName(node.item)}</bdi>
                </span>
              );
            const markClass =
              mark?.kind === 'new'
                ? 'border-dashed border-accent bg-selected'
                : mark?.kind === 'removed'
                  ? 'border-dashed border-line-strong bg-sunken text-fg-muted line-through'
                  : mark?.kind === 'enlarged'
                    ? 'border-accent bg-canvas'
                    : 'border-fg bg-canvas';
            const shapeClass =
              node.kind === 'table'
                ? `z-10 border-2 ${markClass} ${node.table.shape === 'ROUND' ? 'rounded-full' : 'rounded-sm'}`
                : 'z-0 border-2 border-dashed border-line-strong bg-sunken';
            const common = `absolute overflow-hidden text-center ${shapeClass}`;
            const label = (
              <span aria-hidden="true" style={labelStyle} className="absolute flex flex-col items-center justify-center overflow-hidden">
                {content}
              </span>
            );
            const tableName =
              node.kind === 'table' ? t('seating.map.tableLabel', { table: nodeName(node), taken: node.table.seatsTaken, capacity: node.table.capacity }) : '';
            const markedName = markText === undefined ? tableName : t('seatingAi.map.marked', { table: tableName, mark: markText });
            const accessibleName =
              node.kind === 'table'
                ? highlight?.state === 'hit'
                  ? t('seatingRelations.mapHits', { table: markedName, count: highlight.count })
                  : markedName
                : t('seating.map.itemLabel', { item: nodeName(node) });
            const seatedGroups = node.kind === 'table' && relations !== undefined ? relations.groups(node.table) : [];
            const relationProps = {
              ...(seatedGroups.length === 0 || relations === undefined ? {} : { title: seatedGroups.map((group) => relations.label(group)).join(', ') }),
              ...(highlight === undefined ? {} : { 'data-relation-table': highlight.state, 'data-group-colour': highlight.state === 'hit' ? highlight.colour : undefined }),
            };
            const peekProps =
              node.kind === 'table' && relations !== undefined
                ? {
                    onPointerEnter: () => {
                      setPointed(node.key);
                    },
                    onPointerLeave: () => {
                      setPointed((current) => (current === node.key ? undefined : current));
                    },
                  }
                : {};
            if (editing === undefined) {
              return (
                <div
                  key={node.key}
                  dir={direction}
                  style={style}
                  className={common}
                  data-map-node={node.key}
                  data-rotation={angle}
                  data-mark={mark?.kind}
                  data-shape={nodeShape(node)}
                  {...relationProps}
                  {...peekProps}
                  // A tap on a read-only map names the table's groups in the caption (no other action).
                  {...(node.kind === 'table' && relations !== undefined
                    ? {
                        onClick: () => {
                          setPointed(undefined);
                          setSelected(node.key);
                        },
                      }
                    : {})}
                >
                  <span className="sr-only">{accessibleName}</span>
                  {label}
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
                data-rotation={angle}
                {...relationProps}
                {...peekProps}
                onFocus={() => {
                  setFocused(node.key);
                }}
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
                  setFocused((current) => (current === node.key ? undefined : current));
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
                {label}
              </button>
            );
          })}
        </div>
      </div>
      {relations !== undefined && (
        // Visual only (the table's accessible description already names its groups through `title`);
        // the height is reserved, so pointing at tables never moves the page.
        <p aria-hidden="true" className="flex min-h-target-row items-center text-sm text-fg-muted print:hidden" data-map-peek>
          {peekNode?.kind === 'table' ? (
            (() => {
              const groups = relations.groups(peekNode.table);
              const table = labels.label(peekNode.table);
              return groups.length === 0 ? (
                t('seatingRelations.mapPeekNone', { table })
              ) : (
                <span className="text-fg">{t('seatingRelations.mapPeek', { table, groups: groups.map((group) => relations.label(group)).join(', ') })}</span>
              );
            })()
          ) : (
            t('seatingRelations.mapPeekHint')
          )}
        </p>
      )}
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
          rotation={canRotate(nodeShape(selectedNode)) ? normalizeAngle(rotationOf(selectedNode)) : undefined}
          onRotate={(angle) => {
            rotate(selectedNode, angle);
          }}
          onClose={() => {
            setSelected(undefined);
          }}
        />
      )}
    </div>
  );
}

function markLabel(t: ReturnType<typeof useI18n>['t'], mark: TableMark): string {
  if (mark.kind === 'new') return t('seatingAi.mark.new');
  if (mark.kind === 'removed') return t('seatingAi.mark.removed');
  return t('seatingAi.mark.enlarged', { from: mark.from, to: mark.to });
}

/** A table on the map: its number large (D-98), the name and "7 / 10" under it, a heart for the couple's table. */
function TableNodeContent({ table, mark }: { table: SeatingTable; mark?: string | undefined }) {
  const labels = useTableLabels();
  return (
    <>
      {mark !== undefined && <span className="text-xs font-semibold no-underline">{mark}</span>}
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
  rotation,
  onRotate,
  onClose,
}: {
  name: string;
  onMove: (key: ArrowKey) => void;
  onEdit: () => void;
  onDelete: () => void;
  isTable: boolean;
  /** The node's angle, or `undefined` for a round table, which doesn't turn (D-108). */
  rotation: number | undefined;
  onRotate: (angle: number) => void;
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
      {rotation !== undefined && (
        <>
          <div className="flex gap-1" dir="ltr">
            <Button
              aria-label={t('seating.map.rotateLeft', { item: name, step: ROTATION_STEP })}
              onPress={() => {
                onRotate(rotateStep(rotation, 'left'));
              }}
              className={rowButton}
            >
              <span aria-hidden="true">↺</span>
            </Button>
            <Button
              aria-label={t('seating.map.rotateRight', { item: name, step: ROTATION_STEP })}
              onPress={() => {
                onRotate(rotateStep(rotation, 'right'));
              }}
              className={rowButton}
            >
              <span aria-hidden="true">↻</span>
            </Button>
          </div>
          {/* Keyed by the angle: a turn by the buttons or the keyboard resets the field. */}
          <AngleField key={rotation} rotation={rotation} onRotate={onRotate} />
        </>
      )}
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

/** The exact angle of the selected node (D-108): a whole number 0–359, applied on Enter or Set. */
function AngleField({ rotation, onRotate }: { rotation: number; onRotate: (angle: number) => void }) {
  const { t } = useI18n();
  const id = useId();
  const [value, setValue] = useState(String(rotation));
  const [invalid, setInvalid] = useState(false);
  const submit = (event: SyntheticEvent) => {
    event.preventDefault();
    const angle = parseAngle(value);
    if (angle === undefined) {
      setInvalid(true);
      return;
    }
    if (angle !== rotation) onRotate(angle);
  };
  const message = fieldErrorMessage(value.trim() === '' ? 'REQUIRED' : 'OUT_OF_RANGE', { min: 0, max: ROTATION_MAX });
  return (
    <form onSubmit={submit} className="flex items-end gap-1" noValidate>
      <div className="w-28">
        <TextInput
          id={id}
          label={t('seating.map.angle')}
          type="number"
          inputMode="numeric"
          dir="ltr"
          value={value}
          onChange={(next) => {
            setValue(next);
            setInvalid(false);
          }}
          error={invalid ? t(message.key, message.values) : undefined}
        />
      </div>
      <button type="submit" className={rowButton}>
        {t('seating.map.setAngle')}
      </button>
    </form>
  );
}
