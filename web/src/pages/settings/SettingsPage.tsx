import { Tab, TabList, TabPanel, Tabs } from 'react-aria-components';
import { useI18n } from '../../i18n/I18nProvider';
import { Page } from '../../shell/Page';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { MealOptionsSection } from './MealOptionsSection';
import { RelationTypesSection } from './RelationTypesSection';
import { SettingsNav } from './SettingsNav';
import { TagsSection } from './TagsSection';
import { WeddingDetailsSection } from './WeddingDetailsSection';

const tabClass =
  'min-h-target cursor-default rounded-t-md border-b-2 border-transparent px-4 py-2 font-medium text-fg-muted outline-none data-hovered:text-fg data-selected:border-accent data-selected:text-fg-accent';

/**
 * `/weddings/:wid/settings` (UX.md §6.11): tabs Details · Meals · Tags · Relations (D-116).
 * VIEWERs and read-only weddings see everything as text.
 */
export function SettingsPage() {
  const { t } = useI18n();
  const { permissions } = useCurrentWedding();
  return (
    <Page titleKey="settings.title">
      <SettingsNav />
      {!permissions.canEdit && !permissions.readOnly && <p className="text-fg-muted">{t('settings.viewerNote')}</p>}
      <Tabs className="flex flex-col gap-4">
        <TabList aria-label={t('settings.tabs')} className="flex gap-2 border-b border-line-subtle">
          <Tab id="details" className={tabClass}>
            {t('settings.tab.details')}
          </Tab>
          <Tab id="meals" className={tabClass}>
            {t('settings.tab.meals')}
          </Tab>
          <Tab id="tags" className={tabClass}>
            {t('settings.tab.tags')}
          </Tab>
          <Tab id="relations" className={tabClass}>
            {t('settings.tab.relations')}
          </Tab>
        </TabList>
        <TabPanel id="details">
          <h2 className="sr-only">{t('settings.tab.details')}</h2>
          <WeddingDetailsSection />
        </TabPanel>
        <TabPanel id="meals">
          <h2 className="mb-4 text-xl font-semibold">{t('settings.tab.meals')}</h2>
          <MealOptionsSection />
        </TabPanel>
        <TabPanel id="tags">
          <h2 className="mb-4 text-xl font-semibold">{t('settings.tab.tags')}</h2>
          <TagsSection />
        </TabPanel>
        <TabPanel id="relations">
          <h2 className="mb-4 text-xl font-semibold">{t('settings.tab.relations')}</h2>
          <RelationTypesSection />
        </TabPanel>
      </Tabs>
    </Page>
  );
}
