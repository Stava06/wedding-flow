import { lazy, type ComponentType } from 'react';
import type { RouteObject } from 'react-router';
import { AppEntryPage } from '../pages/AppEntryPage';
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
// the CSP's script-src 'self' covers them). The list and the shell stay in the main chunk, and so
// does /invite: its token must leave the address bar before any network round trip (API.md §B2
// step 1; main.tsx also strips it before the router renders).
const CreateWeddingPage = lazy(() => import('../pages/CreateWeddingPage').then((m) => ({ default: m.CreateWeddingPage })));
const SettingsPage = lazy(() => import('../pages/settings/SettingsPage').then((m) => ({ default: m.SettingsPage })));
const MembersPage = lazy(() => import('../pages/settings/MembersPage').then((m) => ({ default: m.MembersPage })));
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

/** The route table of UX.md §2.2. Screens of later slices are placeholders. Paths carry ids only. */
export const routes: RouteObject[] = [
  {
    element: <RootLayout />,
    errorElement: <RootRouteError />,
    children: [
      {
        element: <PublicLayout />,
        children: [
          { index: true, element: <LandingPage /> },
          { path: 'rsvp', element: <PlaceholderPage titleKey="rsvp.title" /> },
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
              { index: true, element: <PlaceholderPage titleKey="dashboard.title" /> },
              { path: 'guests', element: <PlaceholderPage titleKey="guests.title" /> },
              { path: 'households/new', element: <PlaceholderPage titleKey="householdNew.title" /> },
              { path: 'households/:householdId', element: <PlaceholderPage titleKey="household.title" /> },
              { path: 'import', element: <PlaceholderPage titleKey="import.title" /> },
              { path: 'import/:importId', element: <PlaceholderPage titleKey="importResult.title" /> },
              { path: 'invitations', element: <PlaceholderPage titleKey="invitations.title" /> },
              { path: 'invitations/:invitationId', element: <PlaceholderPage titleKey="invitation.title" /> },
              { path: 'seating', element: <PlaceholderPage titleKey="seating.title" /> },
              { path: 'seating/print', element: <PlaceholderPage titleKey="seatingPrint.title" /> },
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
