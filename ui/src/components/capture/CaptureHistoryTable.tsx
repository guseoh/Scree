import { useState } from 'react';
import { Edit2, RefreshCw, Settings2, Sparkles, Trash2 } from 'lucide-react';
import { useI18n } from '../../i18n';
import type { CaptureSummary } from '../../types/scree';
import { CompletenessBadge } from '../common/CommonBadges';
import { formatDurationNanos } from '../common/format';

export function CaptureHistoryTable({
  captures,
  labelFilter,
  tagFilter,
  onLabelFilterChange,
  onTagFilterChange,
  compareIds,
  onToggleCompare,
  onOpenCapture,
  onSaveEdit,
  onReindex,
  onDelete,
  onSeedDemo,
  onOpenConnectionSetup,
  seedingDemo,
  savingId,
  reindexingId,
  deletingId,
}: {
  captures: CaptureSummary[];
  labelFilter: string;
  tagFilter: string;
  onLabelFilterChange: (value: string) => void;
  onTagFilterChange: (value: string) => void;
  compareIds: string[];
  onToggleCompare: (captureId: string) => void;
  onOpenCapture: (captureId: string) => void;
  onSaveEdit: (item: { id: string; label: string; tags: string }, onDone: () => void) => void;
  onReindex: (captureId: string) => void;
  onDelete: (captureId: string) => void;
  onSeedDemo: () => void;
  onOpenConnectionSetup: () => void;
  seedingDemo: boolean;
  savingId?: string;
  reindexingId?: string;
  deletingId?: string;
}) {
  const { locale, t } = useI18n();
  const [editing, setEditing] = useState<{ id: string; label: string; tags: string } | null>(null);

  return (
    <div className="card">
      <div className="card-title">
        <span>{t.historyTitle(captures.length)}</span>
        {captures.length > 0 && (
          <div className="toolbar">
            <input
              className="input"
              style={{ width: 160, height: 28 }}
              placeholder={t.filterLabelPlaceholder}
              aria-label={t.filterLabelPlaceholder}
              value={labelFilter}
              onChange={(e) => onLabelFilterChange(e.target.value)}
            />
            <input
              className="input"
              style={{ width: 130, height: 28 }}
              placeholder={t.filterTagPlaceholder}
              aria-label={t.filterTagPlaceholder}
              value={tagFilter}
              onChange={(e) => onTagFilterChange(e.target.value)}
            />
          </div>
        )}
      </div>

      {captures.length === 0 ? (
        <div className="empty-state">
          <h3 className="empty-state-title">{t.historyEmptyTitle}</h3>
          <p className="empty-state-desc">
            {locale === 'ko'
              ? '샘플 체크아웃 시나리오(튜닝 전/후 2건)로 바로 탐색하거나, 로컬 Spring Boot 앱을 연결해 캡처를 시작하세요.'
              : 'Load the Checkout Before/After demo pair to explore every screen, or connect a local Spring Boot app.'}
          </p>
          <div className="empty-state-actions">
            <button className="btn btn-primary" onClick={onSeedDemo} disabled={seedingDemo}>
              <Sparkles size={13} />
              {seedingDemo ? t.loadingDemo : t.loadDemoBtn}
            </button>
            <button className="btn" onClick={onOpenConnectionSetup}>
              <Settings2 size={13} />
              {locale === 'ko' ? 'Spring Boot 연결 설정' : 'Connection Setup'}
            </button>
          </div>
        </div>
      ) : (
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th style={{ width: 34 }}>{t.colCmp}</th>
                <th>{t.colLabelId}</th>
                <th>{t.colStatus}</th>
                <th>{t.colDuration}</th>
                <th>{t.colEventsDrop}</th>
                <th style={{ textAlign: 'right' }}>{t.colActions}</th>
              </tr>
            </thead>
            <tbody>
              {captures.map((c) => {
                const isEditing = editing?.id === c.captureId;
                const isSaving = savingId === c.captureId;
                const isReindexing = reindexingId === c.captureId;
                const isDeleting = deletingId === c.captureId;
                return (
                  <tr
                    key={c.captureId}
                    className={isEditing ? undefined : 'clickable'}
                    onClick={() => {
                      if (!isEditing) onOpenCapture(c.captureId);
                    }}
                  >
                    <td onClick={(e) => e.stopPropagation()}>
                      <input
                        type="checkbox"
                        checked={compareIds.includes(c.captureId)}
                        onChange={() => onToggleCompare(c.captureId)}
                        aria-label={`Select ${c.label} for compare`}
                      />
                    </td>
                    <td>
                      {isEditing ? (
                        <div
                          style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}
                          onClick={(e) => e.stopPropagation()}
                        >
                          <input
                            className="input"
                            style={{ width: 180, height: 28 }}
                            aria-label="Edit capture label"
                            value={editing.label}
                            onChange={(e) => setEditing({ ...editing, label: e.target.value })}
                          />
                          <input
                            className="input"
                            style={{ width: 140, height: 28 }}
                            placeholder="tags"
                            aria-label="Edit capture tags"
                            value={editing.tags}
                            onChange={(e) => setEditing({ ...editing, tags: e.target.value })}
                          />
                          <button
                            className="btn btn-primary btn-sm"
                            disabled={isSaving}
                            onClick={() => onSaveEdit(editing, () => setEditing(null))}
                          >
                            {isSaving ? t.saving : t.save}
                          </button>
                          <button className="btn btn-sm" disabled={isSaving} onClick={() => setEditing(null)}>
                            {t.cancel}
                          </button>
                        </div>
                      ) : (
                        <div>
                          <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>{c.label}</div>
                          <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)', marginTop: 1 }}>
                            {c.captureId}
                            {c.poolName ? ` · ${c.poolName}${c.maxPoolSize ? `(${c.maxPoolSize})` : ''}` : ''}
                            {c.tags.length > 0 ? ` · ${c.tags.join(', ')}` : ''}
                          </div>
                        </div>
                      )}
                    </td>
                    <td>
                      <CompletenessBadge status={c.status} completeness={c.completeness} />
                    </td>
                    <td className="mono-num">{formatDurationNanos(c.durationNanos)}</td>
                    <td className="mono-num">
                      {c.observedEvents.toLocaleString()}
                      {c.droppedEvents > 0 && (
                        <span style={{ color: 'var(--status-error)', marginLeft: 4 }}>
                          (-{c.droppedEvents})
                        </span>
                      )}
                    </td>
                    <td onClick={(e) => e.stopPropagation()}>
                      <div style={{ display: 'flex', gap: 4, justifyContent: 'flex-end' }}>
                        <button
                          className="btn btn-ghost btn-icon"
                          title={t.actionEdit}
                          aria-label={`${t.actionEdit} ${c.label}`}
                          disabled={isSaving || isDeleting}
                          onClick={() =>
                            setEditing({ id: c.captureId, label: c.label, tags: c.tags.join(', ') })
                          }
                        >
                          <Edit2 size={13} />
                        </button>
                        <button
                          className="btn btn-ghost btn-icon"
                          title={t.actionReindex}
                          aria-label={`${t.actionReindex} ${c.label}`}
                          disabled={isReindexing || isDeleting}
                          onClick={() => onReindex(c.captureId)}
                        >
                          <RefreshCw size={13} />
                        </button>
                        <button
                          className="btn btn-ghost btn-icon"
                          style={{ color: 'var(--status-error)' }}
                          title={t.actionDelete}
                          aria-label={`${t.actionDelete} ${c.label}`}
                          disabled={isDeleting || isReindexing}
                          onClick={() => {
                            if (window.confirm(t.confirmDelete(c.label))) {
                              onDelete(c.captureId);
                            }
                          }}
                        >
                          <Trash2 size={13} />
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
