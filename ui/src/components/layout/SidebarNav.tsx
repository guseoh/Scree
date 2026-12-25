import {
  BarChart3,
  Clock,
  Database,
  GitCompare,
  Lock,
  Radio,
} from 'lucide-react';
import { NavLink } from 'react-router-dom';

export function SidebarNav({ activeCaptureId }: { activeCaptureId?: string }) {
  const cap = activeCaptureId ? encodeURIComponent(activeCaptureId) : '';
  const hasCap = Boolean(activeCaptureId);

  return (
    <nav className="sidebar" aria-label="Primary navigation">
      <NavLink to="/captures" end className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}>
        <Radio size={15} />
        <span>Capture</span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/overview` : '/captures'}
        aria-disabled={!hasCap || undefined}
        tabIndex={hasCap ? undefined : -1}
        className={({ isActive }) => `nav-item${isActive && hasCap ? ' active' : ''}${hasCap ? '' : ' disabled'}`}
      >
        <BarChart3 size={15} />
        <span>Overview</span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/timeline` : '/captures'}
        aria-disabled={!hasCap || undefined}
        tabIndex={hasCap ? undefined : -1}
        className={({ isActive }) => `nav-item${isActive && hasCap ? ' active' : ''}${hasCap ? '' : ' disabled'}`}
      >
        <Clock size={15} />
        <span>Timeline</span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/locks` : '/captures'}
        aria-disabled={!hasCap || undefined}
        tabIndex={hasCap ? undefined : -1}
        className={({ isActive }) => `nav-item${isActive && hasCap ? ' active' : ''}${hasCap ? '' : ' disabled'}`}
      >
        <Lock size={15} />
        <span>Lock Graph</span>
      </NavLink>
      <NavLink
        to={hasCap ? `/captures/${cap}/sql` : '/captures'}
        aria-disabled={!hasCap || undefined}
        tabIndex={hasCap ? undefined : -1}
        className={({ isActive }) => `nav-item${isActive && hasCap ? ' active' : ''}${hasCap ? '' : ' disabled'}`}
      >
        <Database size={15} />
        <span>SQL Hotspot</span>
      </NavLink>
      <NavLink to="/compare" className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}>
        <GitCompare size={15} />
        <span>Compare</span>
      </NavLink>
    </nav>
  );
}
