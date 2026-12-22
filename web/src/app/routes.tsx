import { lazy, type ComponentType } from 'react';
import type { RouteObject } from 'react-router';
import { AppEntryPage } from '../pages/AppEntryPage';
import { DashboardPage } from '../pages/dashboard/DashboardPage';
import { InvitePage } from '../pages/InvitePage';
import { LandingPage } from '../pages/LandingPage';
import { NotFoundPage } from '../pages/NotFoundPage';
import { SignedOutPage } from '../pages/SignedOutPage';
import { WeddingsPage } from '../pages/WeddingsPage';
import { LazyPage } from '../shell/LazyPage';
import { PlaceholderPage } from '../shell/Page';
import { PortalLayout, PortalPageLayout } from '../shell/PortalLayout';
import { PublicLayout } from '../shell/PublicLayout';
import { RootLayout } from '../shell/RootLayout';
import { RootRouteError, RouteError } from '../shell/RouteError';
import { WeddingLayout } from '../shell/WeddingLayout';

// Rarely visited screens are split into their own chunks (Vite emits them as same-origin files, so
// the CSP's script-src 'self' covers them). The list, the dashboard (a wedding's landing screen) and
// the shell stay in the main chunk, and so does /invite: its token must leave the address bar before
// any network round trip (API.md §B2 step 1; main.tsx also strips it before the router renders).
const CreateWeddingPage = lazy(() => import('../pages/CreateWeddingPage').then((m) => ({ default: m.CreateWeddingPage })));
const SettingsPage = lazy(() => import('../pages/settings/SettingsPage').then((m) => ({ default: m.SettingsPage })));
const MembersPage = lazy(() => import('../pages/settings/MembersPage').then((m) => ({ default: m.MembersPage })));
const GuestListPage = lazy(() => import('../pages/guests/GuestListPage').then((m) => ({ default: m.GuestListPage })));
const NewGuestPage = lazy(() => import('../pages/guests/NewGuestPage').then((m) => ({ default: m.NewGuestPage })));
const AddSeveralGuestsPage = lazy(() => import('../pages/guests/several/AddSeveralGuestsPage').then((m) => ({ default: m.AddSeveralGuestsPage })));
const AddFromContactsPage = lazy(() => import('../pages/guests/contacts/AddFromContactsPage').then((m) => ({ default: m.AddFromContactsPage })));
const NewHouseholdPage = lazy(() => import('../pages/guests/NewHouseholdPage').then((m) => ({ default: m.NewHouseholdPage })));
const HouseholdPage = lazy(() => import('../pages/guests/HouseholdPage').then((m) => ({ default: m.HouseholdPage })));
const ImportUploadPage = lazy(() => import('../pages/import/ImportUploadPage').then((m) => ({ default: m.ImportUploadPage })));
const ImportPreviewPage = lazy(() => import('../pages/import/ImportPreviewPage').then((m) => ({ default: m.ImportPreviewPage })));
const InvitationsPage = lazy(() => import('../pages/invitations/InvitationsPage').then((m) => ({ default: m.InvitationsPage })));
const InvitationDetailPage = lazy(() =>
  import('../pages/invitations/InvitationDetailPage').then((m) => ({ default: m.InvitationDetailPage })),
);
const SeatingPage = lazy(() => import('../pages/seating/SeatingPage').then((m) => ({ default: m.SeatingPage })));
const SeatingSetupPage = lazy(() => import('../pages/seating/SeatingSetupPage').then((m) => ({ default: m.SeatingSetupPage })));
const SeatingSuggestPage = lazy(() => import('../pages/seating/ai/SeatingSuggestPage').then((m) => ({ default: m.SeatingSuggestPage })));
const SeatingPrintPage = lazy(() => import('../pages/seating/SeatingPrintPage').then((m) => ({ default: m.SeatingPrintPage })));
const DangerPage = lazy(() => import('../pages/settings/DangerPage').then((m) => ({ default: m.DangerPage })));

/** A lazily loaded page: a Suspense skeleton, and a friendly error if its chunk can't be loaded. */
function lazyRoute(path: string, Component: ComponentType): RouteObject {
  return {
    path,
    element: (
      <LazyPage>
        <Component />
      </LazyPage>
    ),
    errorElement: <RouteError />,
  };
}

/**
 * The route table of UX.md §2.2. Screens of later slices are placeholders. Paths carry ids only.
 * `/rsvp` isn't here: it is its own entry, rsvp.html (D-63; src/rsvp/).
 */
export const routes: RouteObject[] = [
  {
    element: <RootLayout />,
    errorElement: <RootRouteError />,
    children: [
      {
        element: <PublicLayout />,
        children: [
          { index: true, element: <LandingPage /> },
          { path: 'invite', element: <InvitePage /> },
          { path: 'signed-out', element: <SignedOutPage /> },
          { path: '*', element: <NotFoundPage /> },
        ],
      },
      {
        element: <PortalLayout />,
        children: [
          {
            element: <PortalPageLayout />,
            children: [
              { path: 'app', element: <AppEntryPage /> },
              { path: 'weddings', element: <WeddingsPage /> },
              lazyRoute('weddings/new', CreateWeddingPage),
              { path: 'account', element: <PlaceholderPage titleKey="account.title" /> },
              { path: 'account/delete', element: <PlaceholderPage titleKey="accountDelete.title" /> },
            ],
          },
          {
            path: 'weddings/:weddingId',
            element: <WeddingLayout />,
            children: [
              { index: true, element: <DashboardPage /> },
              lazyRoute('guests', GuestListPage),
              lazyRoute('guests/new', NewGuestPage),
              lazyRoute('guests/from-contacts', AddFromContactsPage),
              lazyRoute('guests/add-several', AddSeveralGuestsPage),
              lazyRoute('households/new', NewHouseholdPage),
              lazyRoute('households/:householdId', HouseholdPage),
              lazyRoute('import', ImportUploadPage),
              lazyRoute('import/:importId', ImportPreviewPage),
              lazyRoute('invitations', InvitationsPage),
              lazyRoute('invitations/:invitationId', InvitationDetailPage),
              lazyRoute('seating', SeatingPage),
              lazyRoute('seating/setup', SeatingSetupPage),
              lazyRoute('seating/print', SeatingPrintPage),
              lazyRoute('seating/suggest', SeatingSuggestPage),
              lazyRoute('settings', SettingsPage),
              lazyRoute('settings/members', MembersPage),
              lazyRoute('settings/danger', DangerPage),
            ],
          },
        ],
      },
    ],
  },
];
