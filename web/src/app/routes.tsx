import type { RouteObject } from 'react-router';
import { AppEntryPage } from '../pages/AppEntryPage';
import { CreateWeddingPage } from '../pages/CreateWeddingPage';
import { InvitePage } from '../pages/InvitePage';
import { LandingPage } from '../pages/LandingPage';
import { NotFoundPage } from '../pages/NotFoundPage';
import { DangerPage } from '../pages/settings/DangerPage';
import { MembersPage } from '../pages/settings/MembersPage';
import { SettingsPage } from '../pages/settings/SettingsPage';
import { SignedOutPage } from '../pages/SignedOutPage';
import { WeddingsPage } from '../pages/WeddingsPage';
import { PlaceholderPage } from '../shell/Page';
import { PortalLayout, PortalPageLayout } from '../shell/PortalLayout';
import { PublicLayout } from '../shell/PublicLayout';
import { RootLayout } from '../shell/RootLayout';
import { WeddingLayout } from '../shell/WeddingLayout';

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
              { path: 'weddings/new', element: <CreateWeddingPage /> },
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
              { path: 'settings', element: <SettingsPage /> },
              { path: 'settings/members', element: <MembersPage /> },
              { path: 'settings/danger', element: <DangerPage /> },
            ],
          },
        ],
      },
    ],
  },
];
