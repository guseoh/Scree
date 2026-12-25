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
  const { t } = useI18n();
  const cap = activeCaptureId ? encodeURIComponent(activeCaptureId) : '';
  const hasCap = Boolean(activeCaptureId);

  return (
    <nav className="sidebar" aria-label="Primary navigation">
      <div className="nav-section-label">{t.navSectionMonitor}</div>
      <NavLink to="/captures" end className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}>
        <span className="nav-item-main">
          <Radio size={15} />
          <span>{t.navCapture}</span>
        </span>
        {captureCount > 0 && <span className="nav-pill mono-num">{captureCount}</span>}
      </NavLink>

      <div className="nav-section-label">{t.navSectionAnalyze}</div>
      <NavLink
        to={hasCap ? `/captures/${cap}/overview` : '/overview'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <BarChart3 size={15} />
          <span>{t.navOverview}</span>
        </span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/timeline` : '/timeline'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <Clock size={15} />
          <span>{t.navTimeline}</span>
        </span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/locks` : '/locks'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <Lock size={15} />
          <span>{t.navLocks}</span>
        </span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/sql` : '/sql'}
        className={({ isActive }) => `nav-item${isActive ? ' active' : ''}${hasCap ? '' : ' muted'}`}
      >
        <span className="nav-item-main">
          <Database size={15} />
          <span>{t.navSql}</span>
        </span>
      </NavLink>

      <div className="nav-section-label">{t.navSectionDiff}</div>
      <NavLink to="/compare" className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}>
        <span className="nav-item-main">
          <GitCompare size={15} />
          <span>{t.navCompare}</span>
        </span>
      </NavLink>
    </nav>
  );
}
