import { useState } from 'react';
import { ArrowUpRight, Edit2, RefreshCw, Sparkles, Trash2 } from 'lucide-react';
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
  seedingDemo: boolean;
  savingId?: string;
  reindexingId?: string;
  deletingId?: string;
}) {
  const { t } = useI18n();
  const [editing, setEditing] = useState<{ id: string; label: string; tags: string } | null>(null);

  return (
    <div className="card">
      <div className="card-title">
        <span>{t.historyTitle(captures.length)}</span>
        <div className="toolbar">
          <input
            className="input"
            style={{ width: 170, height: 32 }}
            placeholder={t.filterLabelPlaceholder}
            aria-label={t.filterLabelPlaceholder}
            value={labelFilter}
            onChange={(e) => onLabelFilterChange(e.target.value)}
          />
          <input
            className="input"
            style={{ width: 150, height: 32 }}
            placeholder={t.filterTagPlaceholder}
            aria-label={t.filterTagPlaceholder}
            value={tagFilter}
            onChange={(e) => onTagFilterChange(e.target.value)}
          />
        </div>
      </div>

      {captures.length === 0 ? (
        <div className="empty-state">
          <h3 className="empty-state-title">{t.historyEmptyTitle}</h3>
          <p className="empty-state-desc">{t.historyEmptyDesc}</p>
          <div className="empty-state-actions">
            <button className="btn btn-primary" onClick={onSeedDemo} disabled={seedingDemo}>
              <Sparkles size={14} />
              {seedingDemo ? t.loadingDemo : t.loadDemoBtn}
            </button>
          </div>
        </div>
      ) : (
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th style={{ width: 38 }}>{t.colCmp}</th>
                <th>{t.colLabelId}</th>
                <th>{t.colStatus}</th>
                <th>{t.colDuration}</th>
                <th>{t.colEventsDrop}</th>
                <th>{t.colPool}</th>
                <th>{t.colSqlMode}</th>
                <th>{t.colActions}</th>
              </tr>
            </thead>
            <tbody>
              {captures.map((c) => {
                const isEditing = editing?.id === c.captureId;
                const isSaving = savingId === c.captureId;
                const isReindexing = reindexingId === c.captureId;
                const isDeleting = deletingId === c.captureId;
                return (
                  <tr key={c.captureId}>
                    <td>
                      <input
                        type="checkbox"
                        checked={compareIds.includes(c.captureId)}
                        onChange={() => onToggleCompare(c.captureId)}
                        aria-label={`Select ${c.label} for compare`}
                      />
                    </td>
                    <td>
                      {isEditing ? (
                        <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}>
                          <input
                            className="input"
                            style={{ width: 180, height: 30 }}
                            aria-label="Edit capture label"
                            value={editing.label}
                            onChange={(e) => setEditing({ ...editing, label: e.target.value })}
                          />
                          <input
                            className="input"
                            style={{ width: 150, height: 30 }}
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
                          <button
                            className="link-btn"
                            style={{ fontFamily: 'var(--font-sans)', fontWeight: 600 }}
                            onClick={() => onOpenCapture(c.captureId)}
                          >
                            {c.label}
                          </button>
                          <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)', marginTop: 2 }}>
                            {c.captureId}
                            {c.tags.length > 0 && ` · [${c.tags.join(', ')}]`}
                          </div>
                        </div>
                      )}
                    </td>
                    <td>
                      <CompletenessBadge status={c.status} completeness={c.completeness} />
                    </td>
                    <td className="mono-num">{formatDurationNanos(c.durationNanos)}</td>
                    <td className="mono-num">
                      {c.observedEvents.toLocaleString()}{' '}
                      <span style={{ color: c.droppedEvents > 0 ? 'var(--status-error)' : 'var(--text-muted)' }}>
                        ({c.droppedEvents})
                      </span>
                    </td>
                    <td className="mono">
                      {c.poolName ?? '—'} {c.maxPoolSize ? `(${c.maxPoolSize})` : ''}
                    </td>
                    <td>
                      <span className="badge badge-muted">{c.sqlFingerprintMode}</span>
                    </td>
                    <td>
                      <div style={{ display: 'flex', gap: 5, alignItems: 'center' }}>
                        <button
                          className="btn btn-sm"
                          onClick={() => onOpenCapture(c.captureId)}
                          title={t.actionOpen}
                        >
                          <ArrowUpRight size={12} /> {t.actionOpen}
                        </button>
                        <button
                          className="btn btn-sm"
                          title={t.actionEdit}
                          aria-label={`${t.actionEdit} ${c.label}`}
                          disabled={isSaving || isDeleting}
                          onClick={() =>
                            setEditing({ id: c.captureId, label: c.label, tags: c.tags.join(', ') })
                          }
                        >
                          <Edit2 size={12} />
                        </button>
                        <button
                          className="btn btn-sm"
                          title={t.actionReindex}
                          aria-label={`${t.actionReindex} ${c.label}`}
                          disabled={isReindexing || isDeleting}
                          onClick={() => onReindex(c.captureId)}
                        >
                          <RefreshCw size={12} />
                        </button>
                        <button
                          className="btn btn-danger btn-sm"
                          title={t.actionDelete}
                          aria-label={`${t.actionDelete} ${c.label}`}
                          disabled={isDeleting || isReindexing}
                          onClick={() => {
                            if (window.confirm(t.confirmDelete(c.label))) {
                              onDelete(c.captureId);
                            }
                          }}
                        >
                          <Trash2 size={12} />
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
