import { Tab, TabList, TabPanel, Tabs } from 'react-aria-components';
import { tabClass, tabListClass } from '../../components/surfaces';
import { useI18n } from '../../i18n/I18nProvider';
import { Page } from '../../shell/Page';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { MealOptionsSection } from './MealOptionsSection';
import { SettingsNav } from './SettingsNav';
import { TagsSection } from './TagsSection';
import { WeddingDetailsSection } from './WeddingDetailsSection';

/**
 * `/weddings/:wid/settings` (UX.md §6.11): tabs Details · Meals · Tags.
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
        <TabList aria-label={t('settings.tabs')} className={tabListClass}>
          <Tab id="details" className={tabClass}>
            {t('settings.tab.details')}
          </Tab>
          <Tab id="meals" className={tabClass}>
            {t('settings.tab.meals')}
          </Tab>
          <Tab id="tags" className={tabClass}>
            {t('settings.tab.tags')}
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
      </Tabs>
    </Page>
  );
}
