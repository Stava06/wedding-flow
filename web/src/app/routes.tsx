import { lazy } from 'react';
import type { RouteObject } from 'react-router';
import { AppEntryPage } from '../pages/AppEntryPage';
import { LandingPage } from '../pages/LandingPage';
import { NotFoundPage } from '../pages/NotFoundPage';
import { SignedOutPage } from '../pages/SignedOutPage';
import { WeddingsPage } from '../pages/WeddingsPage';
import { PlaceholderPage } from '../shell/Page';
import { PortalLayout, PortalPageLayout } from '../shell/PortalLayout';
import { PublicLayout } from '../shell/PublicLayout';
import { RootLayout } from '../shell/RootLayout';
import { WeddingLayout } from '../shell/WeddingLayout';
import { LazyPage } from '../shell/LazyPage';

// Rarely visited screens are split into their own chunks (Vite emits them as same-origin files, so
// the CSP's script-src 'self' covers them). The list and the shell stay in the main chunk.
const CreateWeddingPage = lazy(() => import('../pages/CreateWeddingPage').then((m) => ({ default: m.CreateWeddingPage })));
const InvitePage = lazy(() => import('../pages/InvitePage').then((m) => ({ default: m.InvitePage })));
const SettingsPage = lazy(() => import('../pages/settings/SettingsPage').then((m) => ({ default: m.SettingsPage })));
const MembersPage = lazy(() => import('../pages/settings/MembersPage').then((m) => ({ default: m.MembersPage })));
const DangerPage = lazy(() => import('../pages/settings/DangerPage').then((m) => ({ default: m.DangerPage })));

/** The route table of UX.md §2.2. Screens of later slices are placeholders. Paths carry ids only. */
export const routes: RouteObject[] = [
  {
    element: <RootLayout />,
    children: [
      {
        element: <PublicLayout />,
        children: [
          { index: true, element: <LandingPage /> },
          { path: 'rsvp', element: <PlaceholderPage titleKey="rsvp.title" /> },
          { path: 'invite', element: (
                  <LazyPage>
                    <InvitePage />
                  </LazyPage>
                ) },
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
              { path: 'weddings/new', element: (
                  <LazyPage>
                    <CreateWeddingPage />
                  </LazyPage>
                ) },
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
              { path: 'settings', element: (
                  <LazyPage>
                    <SettingsPage />
                  </LazyPage>
                ) },
              { path: 'settings/members', element: (
                  <LazyPage>
                    <MembersPage />
                  </LazyPage>
                ) },
              { path: 'settings/danger', element: (
                  <LazyPage>
                    <DangerPage />
                  </LazyPage>
                ) },
            ],
          },
        ],
      },
    ],
  },
];
