import {
  BarChart3,
  Clock,
  Database,
  GitCompare,
  Lock,
  Radio,
} from 'lucide-react';
import { NavLink } from 'react-router-dom';
import { useI18n } from '../../i18n';

export function SidebarNav({
  activeCaptureId,
  captureCount = 0,
}: {
  activeCaptureId?: string;
  captureCount?: number;
}) {
  const { locale } = useI18n();
  const cap = activeCaptureId ? encodeURIComponent(activeCaptureId) : '';
  const hasCap = Boolean(activeCaptureId);

  const labels =
    locale === 'ko'
      ? { capture: '캡처', overview: '개요', timeline: '타임라인', locks: '락 경합', sql: 'SQL', compare: '비교' }
      : { capture: 'Captures', overview: 'Overview', timeline: 'Timeline', locks: 'Locks', sql: 'SQL', compare: 'Compare' };

  return (
    <nav className="sidebar" aria-label="Primary navigation">
      <NavLink to="/captures" end className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}>
        <span className="nav-item-main">
          <Radio size={14} />
          <span>{labels.capture}</span>
        </span>
        {captureCount > 0 && <span className="nav-pill mono-num">{captureCount}</span>}
      </NavLink>

      <div className="nav-divider" />

      <NavLink
        to={hasCap ? `/captures/${cap}/overview` : '/overview'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <BarChart3 size={14} />
          <span>{labels.overview}</span>
        </span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/timeline` : '/timeline'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <Clock size={14} />
          <span>{labels.timeline}</span>
        </span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/locks` : '/locks'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <Lock size={14} />
          <span>{labels.locks}</span>
        </span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/sql` : '/sql'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <Database size={14} />
          <span>{labels.sql}</span>
        </span>
      </NavLink>

      <div className="nav-divider" />

      <NavLink to="/compare" className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}>
        <span className="nav-item-main">
          <GitCompare size={14} />
          <span>{labels.compare}</span>
        </span>
      </NavLink>
    </nav>
  );
}
