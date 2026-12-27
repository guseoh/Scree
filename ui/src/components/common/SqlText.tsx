import { useState } from 'react';
import { useI18n } from '../../i18n';
import { collapseSql, COLLAPSED_SQL_LENGTH, isPossiblyTruncated, type SqlSegment } from './sqlDiff';

interface SqlTextProps {
  sql: string;
  segments?: SqlSegment[];
  full?: boolean;
}

export function SqlText({ sql, segments, full = false }: SqlTextProps) {
  const { t } = useI18n();
  const shown = full ? (segments ?? [{ text: sql, differs: false }]) : collapseSql(sql, segments);
  return (
    <>
      <code className={full ? 'sql-code sql-code-full' : 'sql-code'}>
        {shown.map((segment, index) =>
          segment.differs ? (
            <mark key={index} className="sql-diff" title={t.sqlDiffHint}>
              {segment.text}
            </mark>
          ) : (
            <span key={index}>{segment.text}</span>
          ),
        )}
      </code>
      {full && isPossiblyTruncated(sql) && <div className="sql-note">{t.sqlTruncatedNote(sql.length)}</div>}
    </>
  );
}

/** For tables whose rows do not expand: long statements get their own show-all toggle. */
export function ExpandableSql({ sql, segments }: Omit<SqlTextProps, 'full'>) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  return (
    <>
      <SqlText sql={sql} segments={segments} full={open} />
      {sql.length > COLLAPSED_SQL_LENGTH && (
        <button
          type="button"
          className="link-btn sql-toggle"
          aria-expanded={open}
          onClick={(e) => {
            e.stopPropagation();
            setOpen((prev) => !prev);
          }}
        >
          {open ? t.sqlCollapse : t.sqlShowFull}
        </button>
      )}
    </>
  );
}
