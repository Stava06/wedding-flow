import { useRef, useState } from 'react';
import { formCardClass } from '../../components/surfaces';
import { Button, Form } from 'react-aria-components';
import { useNavigate } from 'react-router';
import { createImport } from '../../api/generated/endpoints/guest/guest';
import { saveTextFile } from '../../api/guests';
import { ApiProblemError } from '../../api/http/problem';
import { checkImportFile, IMPORT_COLUMNS, IMPORT_MAX_ROWS, IMPORT_TEMPLATE } from '../../api/imports';
import { weddingPath } from '../../api/weddings';
import { primaryButton, secondaryButton } from '../../components/buttons';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { Breadcrumbs } from '../guests/HouseholdPage';

/** Upload errors with their own text (UX.md §6.7 "States"). */
function uploadErrorKey(error: unknown) {
  if (!(error instanceof ApiProblemError)) return undefined;
  if (error.status === 413) return 'import.error.tooLarge' as const;
  const code = error.problem.errors?.[0]?.code;
  if (error.status === 400) {
    switch (code) {
      case 'CSV_ENCODING':
        return 'import.error.encoding' as const;
      case 'CSV_HEADER':
        return 'import.error.header' as const;
      case 'CSV_TOO_MANY_ROWS':
        return 'import.error.tooManyRows' as const;
      case 'MALFORMED_BODY':
        return 'import.error.malformed' as const;
      default:
        return 'import.error.invalid' as const;
    }
  }
  if (error.code === 'ROLE') return 'import.error.role' as const;
  return undefined;
}

/**
 * Import, upload step (`/weddings/:wid/import`, UX.md §6.7, GST-5): a file input (the accessible
 * path; drag-and-drop is an enhancement left for later), the CSV columns, "Download template", the
 * limits, and the client's check of extension and size before uploading. On 201 → the preview.
 */
export function ImportUploadPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const navigate = useNavigate();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const [file, setFile] = useState<File>();
  const [error, setError] = useState<string>();
  const [pending, setPending] = useState(false);
  const input = useRef<HTMLInputElement>(null);

  if (!permissions.canEdit) {
    return (
      <Page titleKey="import.title">
        <p>{wedding.myRole === 'VIEWER' ? t('import.error.role') : t('import.readOnly')}</p>
      </Page>
    );
  }

  const upload = async () => {
    if (file === undefined) {
      setError(t('import.chooseFile'));
      input.current?.focus();
      return;
    }
    const problem = checkImportFile(file);
    if (problem !== undefined) {
      setError(t(problem === 'NOT_CSV' ? 'import.error.notCsv' : problem === 'EMPTY' ? 'import.error.empty' : 'import.error.tooLarge'));
      input.current?.focus();
      return;
    }
    setError(undefined);
    setPending(true);
    announce(t('import.checking'));
    try {
      const batch = await createImport(wedding.id, { file });
      void navigate(weddingPath(wedding.id, `import/${batch.id}`));
    } catch (failure) {
      const key = uploadErrorKey(failure);
      if (key === undefined) onActionError(failure);
      else {
        setError(t(key, { columns: IMPORT_COLUMNS.join(', '), max: IMPORT_MAX_ROWS }));
        input.current?.focus();
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <Page titleKey="import.title" description={t('import.intro')} back={<Breadcrumbs items={[{ label: t('guests.title'), to: weddingPath(wedding.id, 'guests') }, { label: t('import.title') }]} />}>
      <div className={formCardClass}>
        <p className="text-fg-muted">{t('import.limits', { rows: IMPORT_MAX_ROWS })}</p>
        <Form
          validationBehavior="aria"
          className="flex flex-col gap-3"
          onSubmit={(event) => {
            event.preventDefault();
            void upload();
          }}
        >
          <div className="flex flex-col gap-1">
            <label htmlFor="import-file" className="font-medium">
              {t('import.file')}
            </label>
            <input
              ref={input}
              id="import-file"
              type="file"
              accept=".csv,text/csv"
              aria-invalid={error !== undefined}
              aria-describedby={error === undefined ? 'import-file-help' : 'import-file-help import-file-error'}
              className="min-h-control rounded-md border border-dashed border-line-strong bg-canvas p-2 text-sm text-fg-muted file:me-3 file:min-h-target-row file:cursor-pointer file:rounded-sm file:border file:border-solid file:border-line file:bg-surface file:px-3 file:font-medium file:text-fg"
              onChange={(event) => {
                setFile(event.target.files?.[0]);
                setError(undefined);
              }}
            />
            <p id="import-file-help" className="text-sm text-fg-muted">
              {t('import.fileHelp')}
            </p>
            {error !== undefined && (
              <p id="import-file-error" role="alert" className="text-sm text-danger-fg">
                {error}
              </p>
            )}
          </div>
          <div className="flex flex-wrap gap-2">
            {/* Not `isPending`: React Aria's pending announcement leaves a node whose label is gone once the
                preview replaces this page (axe role-img-alt); "Checking the file…" is announced instead. */}
            <Button type="submit" isDisabled={pending} className={primaryButton}>
              {pending ? t('import.checking') : t('import.upload')}
            </Button>
            <Button
              onPress={() => {
                saveTextFile(IMPORT_TEMPLATE, 'weddingflow-guests-template.csv');
              }}
              className={secondaryButton}
            >
              {t('import.template')}
            </Button>
          </div>
        </Form>
        <section aria-labelledby="import-columns" className="flex flex-col gap-2">
          <h2 id="import-columns" className="text-lg font-semibold">
            {t('import.columns')}
          </h2>
          <ul className="flex list-disc flex-col gap-1 ps-6">
            {IMPORT_COLUMNS.map((column) => (
              <li key={column}>
                <code dir="ltr">{column}</code> {t(`import.column.${column}`)}
              </li>
            ))}
          </ul>
        </section>
      </div>
    </Page>
  );
}
