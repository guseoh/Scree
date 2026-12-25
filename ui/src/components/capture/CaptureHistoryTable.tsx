import { useState } from 'react';
import { Edit2, RefreshCw, Trash2 } from 'lucide-react';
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
  savingId?: string;
  reindexingId?: string;
  deletingId?: string;
}) {
  const [editing, setEditing] = useState<{ id: string; label: string; tags: string } | null>(null);

  return (
    <div className="card">
      <div className="card-title">
        <span>Capture History ({captures.length})</span>
        <div className="toolbar">
          <input
            className="input"
            placeholder="Filter label..."
            aria-label="Filter captures by label"
            value={labelFilter}
            onChange={(e) => onLabelFilterChange(e.target.value)}
          />
          <input
            className="input"
            placeholder="Filter tag..."
            aria-label="Filter captures by tag"
            value={tagFilter}
            onChange={(e) => onTagFilterChange(e.target.value)}
          />
        </div>
      </div>

      {captures.length === 0 ? (
        <div className="empty-state">
          No captures recorded in local SQLite store yet. Start a capture above to begin profiling.
        </div>
      ) : (
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th style={{ width: 32 }}>Cmp</th>
                <th>Label / ID</th>
                <th>Status</th>
                <th>Duration</th>
                <th>Events (Drop)</th>
                <th>Pool</th>
                <th>SQL Mode</th>
                <th>Actions</th>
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
                        <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                          <input
                            className="input"
                            aria-label="Edit capture label"
                            value={editing.label}
                            onChange={(e) => setEditing({ ...editing, label: e.target.value })}
                          />
                          <input
                            className="input"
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
                            {isSaving ? 'Saving...' : 'Save'}
                          </button>
                          <button className="btn btn-sm" disabled={isSaving} onClick={() => setEditing(null)}>
                            Cancel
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
                          <div className="mono" style={{ fontSize: 11, color: 'var(--text-muted)' }}>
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
                      <div style={{ display: 'flex', gap: 4 }}>
                        <button
                          className="btn btn-sm"
                          title="Edit label and tags"
                          aria-label={`Edit ${c.label}`}
                          disabled={isSaving || isDeleting}
                          onClick={() =>
                            setEditing({ id: c.captureId, label: c.label, tags: c.tags.join(', ') })
                          }
                        >
                          <Edit2 size={12} />
                        </button>
                        <button
                          className="btn btn-sm"
                          title="Reindex from events.jsonl"
                          aria-label={`Reindex ${c.label}`}
                          disabled={isReindexing || isDeleting}
                          onClick={() => onReindex(c.captureId)}
                        >
                          <RefreshCw size={12} />
                        </button>
                        <button
                          className="btn btn-danger btn-sm"
                          title="Delete capture"
                          aria-label={`Delete ${c.label}`}
                          disabled={isDeleting || isReindexing}
                          onClick={() => {
                            if (window.confirm(`Delete capture "${c.label}" and its local events?`)) {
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
