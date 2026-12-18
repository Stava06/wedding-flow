// Slice 7.2 screens against the mocked BFF (src/test/api.ts): wedding picker, create wedding,
// settings (details with 409 merge, meal options), members and co-owner invites, cancel and delete.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { MealOption, Member, MemberInvite } from '../api/generated/model';
import { api, callsTo, json, me, ME_PATH, problem, wedding, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { plain } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const ME_ID = '0190a1b2-0000-7000-8000-0000000000aa';
const ALEX_ID = '0190a1b2-0000-7000-8000-0000000000cc';

/** Bodies sent to a route, parsed. */
function bodiesOf(key: string): unknown[] {
  return api.fetch.mock.calls
    .filter(([input, init]) => `${(init?.method ?? 'GET').toUpperCase()} ${new URL(input as string, window.location.href).pathname}` === key)
    .map(([, init]) => (typeof init?.body === 'string' ? (JSON.parse(init.body) as unknown) : undefined));
}

function headersOf(key: string, call = 0): Headers {
  const found = api.fetch.mock.calls.filter(
    ([input, init]) => `${(init?.method ?? 'GET').toUpperCase()} ${new URL(input as string, window.location.href).pathname}` === key,
  )[call];
  return new Headers(found?.[1]?.headers);
}

function member(overrides: Partial<Member> = {}): Member {
  return {
    userId: ME_ID,
    displayName: 'Dana Levi',
    email: 'dana@example.test',
    role: 'OWNER',
    joinedAt: '2026-12-01T10:00:00Z',
    version: 1,
    ...overrides,
  };
}

const alex = (overrides: Partial<Member> = {}) =>
  member({ userId: ALEX_ID, displayName: 'Alex Cohen', email: 'alex@example.test', role: 'EDITOR', version: 5, ...overrides });

function meal(id: string, name: string, sortOrder: number, overrides: Partial<MealOption> = {}): MealOption {
  return { id: `0190a1b2-0000-7000-8000-00000000m${id}`, name, sortOrder, retired: false, version: 1, ...overrides };
}

function invite(overrides: Partial<MemberInvite> = {}): MemberInvite {
  return {
    id: '0190a1b2-0000-7000-8000-0000000000i1',
    email: 'jo@example.test',
    role: 'EDITOR',
    status: 'PENDING',
    expiresAt: '2026-12-23T10:00:00Z',
    createdAt: '2026-12-16T10:00:00Z',
    invitedByUserId: ME_ID,
    ...overrides,
  };
}

function withWedding(overrides: Parameters<typeof weddingDetail>[0] = {}) {
  api.routes.set(WEDDING_PATH, () => json(weddingDetail(overrides)));
}

function withMembers(members: Member[], invites: MemberInvite[] = []) {
  api.routes.set(`GET ${BASE}/members`, () => json(members));
  api.routes.set(`GET ${BASE}/member-invites`, () => json(invites));
}

function field(name: string): HTMLElement {
  return screen.getByRole('textbox', { name: new RegExp(`^${name}`) });
}

describe('wedding picker /weddings (UX.md §6.2)', () => {
  it('lists the weddings with date, status, role and the shared marker', async () => {
    api.routes.set(ME_PATH, () =>
      json(
        me({
          weddings: [
            wedding(WEDDING_ID, 'Dana & Noa'),
            { ...wedding('0190a1b2-0000-7000-8000-000000000002', 'Sam & Kim'), status: 'CANCELLED', role: 'VIEWER', inMyWorkspace: false },
          ],
        }),
      ),
    );
    renderApp('/weddings');

    const first = await screen.findByRole('link', { name: /Dana & Noa/ });
    expect(first).toHaveAttribute('href', `/weddings/${WEDDING_ID}`);
    expect(within(first).getByText('June 20, 2027')).toBeInTheDocument();
    expect(within(first).getByText('You: Owner')).toBeInTheDocument();
    const second = screen.getByRole('link', { name: /Sam & Kim/ });
    expect(within(second).getByText('Cancelled')).toBeInTheDocument();
    expect(within(second).getByText('Shared with you')).toBeInTheDocument();
    expect(within(second).getByText('You: Viewer')).toBeInTheDocument();
  });

  it('offers to create the first wedding when there is none', async () => {
    renderApp('/weddings');
    expect(await screen.findByText(/You don't have a wedding yet/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Create wedding' })).toHaveAttribute('href', '/weddings/new');
  });
});

describe('create wedding /weddings/new (UX.md §6.3, §10.1)', () => {
  it('validates step 1, prefills the name, then creates and opens the wedding', async () => {
    const user = userEvent.setup();
    api.routes.set('POST /api/v1/weddings', () => json(weddingDetail({ displayName: 'Dana & Noa' }), 201));
    const { router } = renderApp('/weddings/new');
    await screen.findByRole('heading', { level: 2, name: 'The basics' });

    await user.click(screen.getByRole('button', { name: 'Next' }));
    const summary = await screen.findByRole('heading', { name: 'There are 3 problems to fix' });
    await waitFor(() => {
      expect(summary).toHaveFocus();
    });
    expect(screen.getByRole('link', { name: 'Partner 1 name: Enter a value.' })).toHaveAttribute('href', '#create-wedding-partner1Name');
    expect(field('Partner 1 name')).toHaveAttribute('aria-invalid', 'true');

    await user.type(field('Partner 1 name'), 'Dana');
    await user.type(field('Partner 2 name'), 'Noa');
    expect(field('Wedding name')).toHaveValue('Dana & Noa');
    fireEvent.change(screen.getByLabelText(/^Wedding date/), { target: { value: '2027-06-20' } });
    await user.click(screen.getByRole('button', { name: 'Next' }));

    expect(await screen.findByRole('heading', { level: 2, name: 'Details for guests' })).toHaveFocus();
    await user.type(field('Venue name'), 'Quinta do Mar');
    await user.click(screen.getByRole('button', { name: 'Back' }));
    expect(field('Partner 1 name')).toHaveValue('Dana'); // kept when going back (3.3.7)
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await user.click(await screen.findByRole('button', { name: 'Create wedding' }));

    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}`);
    });
    const [body] = bodiesOf('POST /api/v1/weddings');
    expect(body).toMatchObject({
      partner1Name: 'Dana',
      partner2Name: 'Noa',
      displayName: 'Dana & Noa',
      eventDate: '2027-06-20',
      venueName: 'Quinta do Mar',
      locale: 'en',
      currency: 'USD', // from the browser's en-US region
    });
    expect(body).not.toHaveProperty('rsvpDeadline');
    expect(await screen.findByText(plain('Dana & Noa is ready.'), { selector: 'p' })).toBeInTheDocument();
  });

  it('maps a 400 field error to its field and reopens that step', async () => {
    const user = userEvent.setup();
    api.routes.set('POST /api/v1/weddings', () =>
      problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/eventDate', code: 'DATE_IN_PAST', detail: 'x' }] }),
    );
    renderApp('/weddings/new');
    await user.type(await screen.findByRole('textbox', { name: /^Partner 1 name/ }), 'Dana');
    fireEvent.change(screen.getByLabelText(/^Wedding date/), { target: { value: '2027-06-20' } });
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await user.click(await screen.findByRole('button', { name: 'Create wedding' }));

    expect(await screen.findByRole('heading', { level: 2, name: 'The basics' })).toBeInTheDocument();
    expect(screen.getByLabelText(/^Wedding date/)).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getAllByText("The date can't be in the past.").length).toBeGreaterThan(0);
    expect(field('Partner 1 name')).toHaveValue('Dana'); // input kept (UX.md §7 rule 5)
  });
});

describe('wedding settings: details (UX.md §6.11, §8.1)', () => {
  it('saves only the changed fields as a merge patch with the version', async () => {
    const user = userEvent.setup();
    api.routes.set(`PATCH ${BASE}`, () => json(weddingDetail({ venueName: 'Casa Azul', version: 4 })));
    renderApp(`/weddings/${WEDDING_ID}/settings`);

    const venue = await screen.findByRole('textbox', { name: /^Venue name/ });
    await user.clear(venue);
    await user.type(venue, 'Casa Azul');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText(/^Saved · /, { selector: 'p' })).toBeInTheDocument();
    expect(bodiesOf(`PATCH ${BASE}`)).toEqual([{ version: 3, venueName: 'Casa Azul' }]);
    expect(headersOf(`PATCH ${BASE}`).get('Content-Type')).toBe('application/merge-patch+json');
    expect(headersOf(`PATCH ${BASE}`).get('X-XSRF-TOKEN')).toBe('b1f0c3a2-test-csrf-token');
  });

  it('keeps the fields read-only while the save is in flight, so nothing typed is lost', async () => {
    const user = userEvent.setup();
    let release: (response: Response) => void = () => undefined;
    api.routes.set(`PATCH ${BASE}`, () => new Promise<Response>((resolve) => (release = resolve)));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    const venue = await screen.findByRole('textbox', { name: /^Venue name/ });
    await user.clear(venue);
    await user.type(venue, 'Casa Azul');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    await waitFor(() => {
      expect(venue).toHaveAttribute('readonly');
    });
    expect(screen.getByRole('textbox', { name: /^Partner 1 name/ })).toHaveAttribute('readonly');
    await user.type(venue, ' Nova'); // ignored, not silently overwritten later
    expect(venue).toHaveValue('Casa Azul');

    release(json(weddingDetail({ venueName: 'Casa Azul', version: 4 })));
    await screen.findByText(/^Saved · /, { selector: 'p' });
    expect(venue).not.toHaveAttribute('readonly');
    await user.type(venue, ' Nova');
    expect(venue).toHaveValue('Casa Azul Nova');
  });

  it('on 409 stale-version merges with their changes and asks only about real conflicts', async () => {
    const user = userEvent.setup();
    let patches = 0;
    api.routes.set(`PATCH ${BASE}`, () => {
      patches += 1;
      return patches === 1 ? problem(409, 'STALE_VERSION', { currentVersion: 4 }) : json(weddingDetail({ version: 5, venueName: 'Casa Azul' }));
    });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    const venue = await screen.findByRole('textbox', { name: /^Venue name/ });
    await user.clear(venue);
    await user.type(venue, 'Casa Azul');
    // Meanwhile the partner changed the venue and the start time.
    withWedding({ version: 4, venueName: 'Quinta Velha', startTime: '17:00' });
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText(/^Someone else changed this wedding while you were editing\./)).toBeInTheDocument();
    expect(screen.getByText('Quinta Velha')).toBeInTheDocument(); // "Their value: Quinta Velha"
    expect(venue).toHaveValue('Casa Azul');
    expect(screen.getByLabelText(/^Start time/)).toHaveValue('17:00'); // only they changed it: taken silently

    await user.click(screen.getByRole('button', { name: 'Keep mine' }));
    expect(screen.getByText('We merged their changes with yours. Review and save.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    await screen.findByText(/^Saved · /, { selector: 'p' });
    expect(bodiesOf(`PATCH ${BASE}`)[1]).toEqual({ version: 4, venueName: 'Casa Azul' });
  });

  it('retries a write once on 503 temporarily-unavailable (D-36)', async () => {
    const user = userEvent.setup();
    let patches = 0;
    api.routes.set(`PATCH ${BASE}`, () => {
      patches += 1;
      if (patches === 1) {
        return new Response(JSON.stringify({ type: 'x/temporarily-unavailable', status: 503, code: 'TEMPORARILY_UNAVAILABLE' }), {
          status: 503,
          headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '0' },
        });
      }
      return json(weddingDetail({ venueName: 'Casa Azul', version: 4 }));
    });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    const venue = await screen.findByRole('textbox', { name: /^Venue name/ });
    await user.clear(venue);
    await user.type(venue, 'Casa Azul');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText(/^Saved · /, { selector: 'p' })).toBeInTheDocument();
    expect(patches).toBe(2);
  });

  it('switches to read-only on 409 wedding-archived and keeps the input to copy', async () => {
    const user = userEvent.setup();
    api.routes.set(`PATCH ${BASE}`, () => {
      withWedding({ status: 'ARCHIVED', archivedAt: '2027-07-21T00:00:00Z', version: 4 });
      return problem(409, 'WEDDING_ARCHIVED', { weddingStatus: 'ARCHIVED' });
    });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    const venue = await screen.findByRole('textbox', { name: /^Venue name/ });
    await user.clear(venue);
    await user.type(venue, 'Casa Azul');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText("Your changes weren't saved")).toBeInTheDocument();
    expect(screen.getByText('Venue name: Casa Azul')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Copy my changes' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
    expect(await screen.findByText(/This wedding was archived on July 21, 2027 and is read-only\./)).toBeInTheDocument();
  });

  it('shows a VIEWER the details as text, without inputs or Save', async () => {
    withWedding({ myRole: 'VIEWER' });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    expect(await screen.findByText('Quinta do Mar')).toBeInTheDocument();
    expect(screen.getByText('June 20, 2027')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Cancel or delete' })).not.toBeInTheDocument();
  });

  it('shows the read-only banner of a cancelled wedding', async () => {
    withWedding({ status: 'CANCELLED', cancelledAt: '2027-03-03T09:00:00Z', myRole: 'EDITOR' });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    expect(
      await screen.findByText('This wedding was cancelled on March 3, 2027 and is read-only. Invitation links no longer work.'),
    ).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
  });
});

describe('wedding settings: meal options (UX.md §6.11, WED-5)', () => {
  const meals = [meal('1', 'Fish', 20), meal('2', 'Vegetarian', 10), meal('3', 'Beef', 30, { retired: true })];

  async function openMeals(user: ReturnType<typeof userEvent.setup>) {
    await user.click(await screen.findByRole('tab', { name: 'Meal options' }));
  }

  it('lists active options by sortOrder and retired ones apart', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/meal-options`, () => json(meals));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await openMeals(user);
    const list = await screen.findByRole('list', { name: /Meal options, in the order/ });
    expect(within(list).getAllByRole('listitem').map((item) => item.textContent)).toEqual([
      expect.stringContaining('Vegetarian'),
      expect.stringContaining('Fish'),
    ]);
    expect(within(screen.getByRole('region', { name: 'Retired' })).getByText('Beef')).toBeInTheDocument();
    expect(callsTo(`GET ${BASE}/meal-options`)).toBe(1);
  });

  it('adds an option and maps 409 name-taken to the field', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/meal-options`, () => json(meals));
    let posts = 0;
    api.routes.set(`POST ${BASE}/meal-options`, () => {
      posts += 1;
      return posts === 1 ? problem(409, 'NAME_TAKEN', { field: 'name' }) : json(meal('4', 'Vegan', 30), 201);
    });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await openMeals(user);
    const input = await screen.findByRole('textbox', { name: 'New meal option' });
    await user.type(input, 'fish');
    await user.click(screen.getByRole('button', { name: 'Add meal option' }));
    expect(await screen.findByText(plain('A meal option called fish already exists.'))).toBeInTheDocument();
    expect(input).toHaveAttribute('aria-invalid', 'true');

    await user.clear(input);
    await user.type(input, 'Vegan');
    await user.click(screen.getByRole('button', { name: 'Add meal option' }));
    await waitFor(() => {
      expect(input).toHaveValue('');
    });
    expect(bodiesOf(`POST ${BASE}/meal-options`)[1]).toEqual({ name: 'Vegan', sortOrder: 30 });
  });

  it('moves an option by swapping sortOrder with its neighbour: two PATCHes, the others untouched', async () => {
    const user = userEvent.setup();
    const three = [meal('1', 'Fish', 5), meal('2', 'Vegetarian', 50), meal('4', 'Pasta', 70, { version: 3 })];
    api.routes.set(`GET ${BASE}/meal-options`, () => json(three));
    for (const option of three) {
      api.routes.set(`PATCH ${BASE}/meal-options/${option.id}`, () => json(option));
    }
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await openMeals(user);

    await user.click(await screen.findByRole('button', { name: plain('Move Pasta up') }));
    await waitFor(() => {
      expect(bodiesOf(`PATCH ${BASE}/meal-options/${meal('2', '', 0).id}`)).toEqual([{ sortOrder: 70, version: 1 }]);
    });
    expect(bodiesOf(`PATCH ${BASE}/meal-options/${meal('4', '', 0).id}`)).toEqual([{ sortOrder: 50, version: 3 }]);
    expect(callsTo(`PATCH ${BASE}/meal-options/${meal('1', '', 0).id}`)).toBe(0);
  });

  it('breaks a sortOrder tie with one PATCH of the moved option', async () => {
    const user = userEvent.setup();
    const tied = [meal('1', 'Fish', 10), meal('2', 'Vegetarian', 10)];
    api.routes.set(`GET ${BASE}/meal-options`, () => json(tied));
    api.routes.set(`PATCH ${BASE}/meal-options/${meal('2', '', 0).id}`, () => json(meal('2', 'Vegetarian', 9)));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await openMeals(user);

    await user.click(await screen.findByRole('button', { name: plain('Move Vegetarian up') }));
    await waitFor(() => {
      expect(bodiesOf(`PATCH ${BASE}/meal-options/${meal('2', '', 0).id}`)).toEqual([{ sortOrder: 9, version: 1 }]);
    });
  });

  it('retires after a confirmation, and reorders with up/down buttons', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/meal-options`, () => json(meals));
    api.routes.set(`DELETE ${BASE}/meal-options/${meal('1', '', 0).id}`, () => new Response(null, { status: 204 }));
    api.routes.set(`PATCH ${BASE}/meal-options/${meal('1', '', 0).id}`, () => json(meal('1', 'Fish', 10)));
    api.routes.set(`PATCH ${BASE}/meal-options/${meal('2', '', 0).id}`, () => json(meal('2', 'Vegetarian', 20)));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await openMeals(user);

    await user.click(await screen.findByRole('button', { name: plain('Move Fish up') }));
    await waitFor(() => {
      expect(bodiesOf(`PATCH ${BASE}/meal-options/${meal('1', '', 0).id}`)).toEqual([{ sortOrder: 10, version: 1 }]);
    });
    expect(bodiesOf(`PATCH ${BASE}/meal-options/${meal('2', '', 0).id}`)).toEqual([{ sortOrder: 20, version: 1 }]);

    await user.click(screen.getByRole('button', { name: plain('Retire Fish') }));
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent("Guests who chose it keep their choice; it won't be offered any more.");
    await user.click(within(dialog).getByRole('button', { name: 'Retire' }));
    await waitFor(() => {
      expect(callsTo(`DELETE ${BASE}/meal-options/${meal('1', '', 0).id}`)).toBe(1);
    });
  });

  it('shows a VIEWER the list without editing controls', async () => {
    const user = userEvent.setup();
    withWedding({ myRole: 'VIEWER' });
    api.routes.set(`GET ${BASE}/meal-options`, () => json(meals));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await openMeals(user);
    expect(await screen.findByText('Fish')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Retire|Move|Rename/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: 'New meal option' })).not.toBeInTheDocument();
  });
});

describe('members and co-owner invites (UX.md §6.12)', () => {
  const membersPath = `/weddings/${WEDDING_ID}/settings/members`;

  it('lets an OWNER change a role, with last-owner errors explained', async () => {
    const user = userEvent.setup();
    withMembers([member(), alex()]);
    api.routes.set(`PATCH ${BASE}/members/${ALEX_ID}`, () => problem(409, 'LAST_OWNER', { weddingId: WEDDING_ID, weddingName: 'Dana & Noa' }));
    renderApp(membersPath);

    expect(await screen.findByText('Owner (you)')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Editor/ }));
    await user.click(await screen.findByRole('option', { name: 'Viewer' }));

    await waitFor(() => {
      expect(bodiesOf(`PATCH ${BASE}/members/${ALEX_ID}`)).toEqual([{ role: 'VIEWER', version: 5 }]);
    });
    expect(headersOf(`PATCH ${BASE}/members/${ALEX_ID}`).get('Content-Type')).toBe('application/merge-patch+json');
    expect(await screen.findByText(plain('Alex Cohen is the only owner of Dana & Noa. Make someone else an owner first.'), { selector: 'p' })).toBeInTheDocument();
  });

  it('removes a member after a confirmation', async () => {
    const user = userEvent.setup();
    withMembers([member(), alex()]);
    api.routes.set(`DELETE ${BASE}/members/${ALEX_ID}`, () => new Response(null, { status: 204 }));
    renderApp(membersPath);
    await user.click(await screen.findByRole('button', { name: plain('Remove Alex Cohen…') }));
    const dialog = await screen.findByRole('alertdialog', { name: plain('Remove Alex Cohen?') });
    await user.click(within(dialog).getByRole('button', { name: 'Remove' }));
    await waitFor(() => {
      expect(callsTo(`DELETE ${BASE}/members/${ALEX_ID}`)).toBe(1);
    });
  });

  it('explains instead of leaving when I am the last owner of a planning wedding', async () => {
    const user = userEvent.setup();
    withMembers([member(), alex()]);
    renderApp(membersPath);
    await user.click(await screen.findByRole('button', { name: 'Leave…' }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent("You're the only owner. Make someone else an owner, or delete the wedding.");
    expect(within(dialog).queryByRole('button', { name: 'Leave' })).not.toBeInTheDocument();
  });

  it('lets the last owner leave a read-only wedding after a stronger warning (D-47)', async () => {
    const user = userEvent.setup();
    withWedding({ status: 'CANCELLED', cancelledAt: '2027-03-03T09:00:00Z' });
    withMembers([member(), alex()]);
    api.routes.set(`DELETE ${BASE}/members/${ME_ID}`, () => new Response(null, { status: 204 }));
    const { router } = renderApp(membersPath);

    expect(await screen.findByText('This wedding is read-only. You can still change roles or leave.')).toBeInTheDocument();
    expect(screen.getByText("Invites can't be sent for a read-only wedding.")).toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: /Email address/ })).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: 'Leave…' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('Nobody will be able to manage this wedding afterwards.');
    await user.click(within(dialog).getByRole('button', { name: 'Leave' }));

    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/weddings');
    });
    expect(callsTo(`DELETE ${BASE}/members/${ME_ID}`)).toBe(1);
  });

  it('shows an EDITOR the members and Leave only, without invites or role controls', async () => {
    withWedding({ myRole: 'EDITOR' });
    withMembers([member({ role: 'EDITOR' }), alex({ role: 'OWNER' })]);
    renderApp(membersPath);
    expect(await screen.findByText('Alex Cohen')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Leave…' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Remove/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Invite someone' })).not.toBeInTheDocument();
    expect(callsTo(`GET ${BASE}/member-invites`)).toBe(0); // owners only
  });

  it.each([
    ['the members page', () => membersPath],
    ['any other page of the wedding', () => `/weddings/${WEDDING_ID}/settings`],
  ])('tells members of an ownerless read-only wedding when it will be anonymized, in the banner on %s', async (_name, path) => {
    withWedding({ status: 'ARCHIVED', archivedAt: '2027-07-21T00:00:00Z', myRole: 'VIEWER' });
    withMembers([member({ role: 'VIEWER' })]);
    renderApp(path());
    expect(
      await screen.findByText(
        "This wedding has no owner. It stays read-only until it's deleted by the workspace owner or anonymized on June 20, 2028.",
      ),
    ).toBeInTheDocument();
  });

  it('sends an invite, maps ALREADY_MEMBER to the email field, and revokes a pending one', async () => {
    const user = userEvent.setup();
    withMembers([member(), alex()], [invite(), invite({ id: '0190a1b2-0000-7000-8000-0000000000i2', email: 'max@example.test', status: 'EXPIRED', role: 'OWNER' })]);
    let posts = 0;
    api.routes.set(`POST ${BASE}/member-invites`, () => {
      posts += 1;
      return posts === 1
        ? problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/email', code: 'ALREADY_MEMBER' }] })
        : json(invite({ email: 'sam@example.test', role: 'EDITOR' }), 201);
    });
    api.routes.set(`DELETE ${BASE}/member-invites/${invite().id}`, () => new Response(null, { status: 204 }));
    renderApp(membersPath);

    const email = await screen.findByRole('textbox', { name: /^Email address/ });
    await user.click(screen.getByRole('button', { name: 'Send invite' }));
    expect(await screen.findByText('Enter a value.')).toBeInTheDocument();
    expect(posts).toBe(0);

    await user.type(email, 'alex@example.test');
    await user.click(screen.getByRole('button', { name: 'Send invite' }));
    expect(await screen.findByText(plain('alex@example.test is already a member.'))).toBeInTheDocument();

    await user.clear(email);
    await user.type(email, 'sam@example.test');
    await user.click(screen.getByRole('radio', { name: 'Editor' }));
    await user.click(screen.getByRole('button', { name: 'Send invite' }));
    expect(await screen.findByText(plain('Invite sent to sam@example.test.'), { selector: 'p' })).toBeInTheDocument();
    expect(bodiesOf(`POST ${BASE}/member-invites`)[1]).toEqual({ email: 'sam@example.test', role: 'EDITOR' });
    expect(email).toHaveValue('');

    expect(screen.getByText('expires Dec 23, 2026')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: plain('Invite max@example.test again') })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: plain('Revoke the invite to jo@example.test') }));
    await user.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Revoke' }));
    await waitFor(() => {
      expect(callsTo(`DELETE ${BASE}/member-invites/${invite().id}`)).toBe(1);
    });
  });

  it('refetches the invites on 409 invite-pending', async () => {
    const user = userEvent.setup();
    withMembers([member()]);
    api.routes.set(`POST ${BASE}/member-invites`, () => problem(409, 'INVITE_PENDING'));
    renderApp(membersPath);
    await user.type(await screen.findByRole('textbox', { name: /^Email address/ }), 'jo@example.test');
    await user.click(screen.getByRole('button', { name: 'Send invite' }));
    expect(await screen.findByText('An invite to this address is already pending.')).toBeInTheDocument();
    await waitFor(() => {
      expect(callsTo(`GET ${BASE}/member-invites`)).toBe(2);
    });
  });
});

describe('cancel and delete (UX.md §6.13, §10.8)', () => {
  const dangerPath = `/weddings/${WEDDING_ID}/settings/danger`;

  it('cancels only after the box is ticked, sending the version', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/cancellation`, () =>
      json(weddingDetail({ status: 'CANCELLED', cancelledAt: '2026-12-17T10:00:00Z', version: 4 })),
    );
    renderApp(dangerPath);
    const cancel = await screen.findByRole('button', { name: 'Cancel wedding' });
    expect(cancel).toHaveAttribute('aria-disabled', 'true');
    await user.click(cancel);
    expect(callsTo(`POST ${BASE}/cancellation`)).toBe(0);

    await user.click(screen.getByRole('checkbox', { name: "I understand this can't be undone" }));
    await user.click(cancel);
    await waitFor(() => {
      expect(bodiesOf(`POST ${BASE}/cancellation`)).toEqual([{ version: 3 }]);
    });
    expect(await screen.findByText(plain('Dana & Noa was cancelled.'), { selector: 'p' })).toBeInTheDocument();
  });

  it('compares the typed name before deleting, then deletes and leaves', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/deletion`, () => new Response(null, { status: 204 }));
    const { router } = renderApp(dangerPath);
    const input = await screen.findByRole('textbox', { name: /^Wedding name/ });
    await user.type(input, 'dana & noa');
    await user.click(screen.getByRole('button', { name: 'Delete wedding' }));
    expect(await screen.findByText("The name doesn't match. Type it exactly as shown.")).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/deletion`)).toBe(0);

    await user.clear(input);
    await user.type(input, ' Dana & Noa ');
    await user.click(screen.getByRole('button', { name: 'Delete wedding' }));
    await waitFor(() => {
      expect(bodiesOf(`POST ${BASE}/deletion`)).toEqual([{ confirmName: 'Dana & Noa' }]);
    });
    await waitFor(() => {
      expect(router.state.location.pathname).not.toBe(dangerPath);
    });
  });

  it('maps the server CONFIRMATION_MISMATCH to the field', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/deletion`, () =>
      problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/confirmName', code: 'CONFIRMATION_MISMATCH' }] }),
    );
    renderApp(dangerPath);
    await user.type(await screen.findByRole('textbox', { name: /^Wedding name/ }), 'Dana & Noa');
    await user.click(screen.getByRole('button', { name: 'Delete wedding' }));
    expect(await screen.findByText("The name doesn't match. Type it exactly as shown.")).toBeInTheDocument();
  });

  it('is not available to an EDITOR', async () => {
    withWedding({ myRole: 'EDITOR' });
    renderApp(dangerPath);
    expect(await screen.findByText("You don't have access to this page.")).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete wedding' })).not.toBeInTheDocument();
  });
});

describe('wedding layout', () => {
  it('shows the not-found page for a wedding the user cannot access (IAM-5)', async () => {
    api.routes.set(WEDDING_PATH, () => problem(404, 'NOT_FOUND'));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeInTheDocument();
  });

  it('shows the wedding name and date in the navigation, and the status when not planning', async () => {
    withWedding({ status: 'COMPLETED' });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    const nav = (await screen.findAllByRole('navigation', { name: 'Wedding' }))[0];
    if (nav === undefined) throw new Error('no navigation');
    expect(await within(nav).findByText('Dana & Noa')).toBeInTheDocument();
    expect(within(nav).getByText('Jun 20, 2027')).toBeInTheDocument();
    expect(within(nav).getByText('Completed')).toBeInTheDocument();
  });

  it('turns a 403 ROLE into a toast and a refetch of the wedding', async () => {
    const user = userEvent.setup();
    api.routes.set(`PATCH ${BASE}`, () => {
      withWedding({ myRole: 'VIEWER', version: 3 });
      return problem(403, 'ROLE', { requiredRole: 'EDITOR' });
    });
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    const venue = await screen.findByRole('textbox', { name: /^Venue name/ });
    await user.type(venue, '!');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));
    expect(await screen.findByText("You don't have permission to do that.", { selector: 'p' })).toBeInTheDocument();
    expect(await screen.findByText('Your role on this wedding is now Viewer.', { selector: 'p' })).toBeInTheDocument();
    await waitFor(() => {
      expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
    });
  });
});
