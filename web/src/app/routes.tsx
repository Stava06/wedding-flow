import { lazy, type ComponentType } from 'react';
import type { RouteObject } from 'react-router';
import { InvitePage } from '../pages/InvitePage';
import { NotFoundPage } from '../pages/NotFoundPage';
import { SignedOutPage } from '../pages/SignedOutPage';
import { LazyPage, RouteHydrateFallback } from '../shell/LazyPage';
import { PlaceholderPage } from '../shell/Page';
import { PublicLayout } from '../shell/PublicLayout';
import { RootLayout } from '../shell/RootLayout';
import { RootRouteError, RouteError } from '../shell/RouteError';

// Code splitting (Vite emits every chunk as a same-origin file, so the CSP's script-src 'self' covers
// them). The main chunk holds the root shell (providers, live regions, toasts, the 401 handling) and
// the small public pages, and /invite stays in it: its token must leave the address bar before any
// network round trip (API.md §B2 step 1; main.tsx also strips it before the router renders).
//
// The landing page (`/`, with styles/landing.css) and the couple portal's chrome (PortalLayout,
// WeddingLayout) with its first screens (/app, /weddings, a wedding's dashboard) are React Router
// lazy routes: a signed-out visitor to `/` downloads the shell and the landing chunk only, and the
// app's pages never load the landing page's CSS. The router loads every lazy route of a match in
// parallel and renders once they are all in, so a layout never flashes a fallback under its parent
// and a deep link doesn't wait for one chunk before it asks for the next. Until the first match is
// loaded, the root route shows RouteHydrateFallback. (The function form of `lazy`: the router
// consumes an object-form `lazy` in place, so a second router over this table, as every test makes,
// would no longer match those routes.)
const landing = () => import('../pages/LandingPage');
const portal = () => import('../shell/PortalLayout');
const wedding = () => import('../shell/WeddingLayout');

// Rarely visited screens are split into their own chunks too, as React.lazy pages under a Suspense
// skeleton (LazyPage), so the portal's chunk stays small as well.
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
    hydrateFallbackElement: <RouteHydrateFallback />,
    children: [
      {
        element: <PublicLayout />,
        children: [
          { index: true, lazy: async () => ({ Component: (await landing()).LandingPage }) },
          { path: 'invite', element: <InvitePage /> },
          { path: 'signed-out', element: <SignedOutPage /> },
          { path: '*', element: <NotFoundPage /> },
        ],
      },
      {
        lazy: async () => ({ Component: (await portal()).PortalLayout }),
        children: [
          {
            lazy: async () => ({ Component: (await portal()).PortalPageLayout }),
            children: [
              { path: 'app', lazy: async () => ({ Component: (await import('../pages/AppEntryPage')).AppEntryPage }) },
              { path: 'weddings', lazy: async () => ({ Component: (await import('../pages/WeddingsPage')).WeddingsPage }) },
              lazyRoute('weddings/new', CreateWeddingPage),
              { path: 'account', element: <PlaceholderPage titleKey="account.title" /> },
              { path: 'account/delete', element: <PlaceholderPage titleKey="accountDelete.title" /> },
            ],
          },
          {
            path: 'weddings/:weddingId',
            lazy: async () => ({ Component: (await wedding()).WeddingLayout }),
            children: [
              { index: true, lazy: async () => ({ Component: (await import('../pages/dashboard/DashboardPage')).DashboardPage }) },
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
