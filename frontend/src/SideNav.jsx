import { NavLink } from 'react-router-dom';
import { logout } from './api';
import { languages, useI18n } from './i18n';
import { useSession } from './session';

// SVG paths (24x24, stroked)
const icons = {
  expenses: 'M4 5h16v14H4z M4 9h16 M8 13h4 M8 16h6',
  formBuilder: 'M5 4h14v16H5z M8 8h8 M8 12h8 M8 16h5',
  processModeller: 'M3 9h5v6H3z M16 9h5v6h-5z M8 12h8 M12 4v4 M12 16v4',
  pin: 'M9 4h6 M10 4v6l-3 4h10l-3-4V4 M12 14v6',
  logout: 'M10 4H5v16h5 M14 8l4 4-4 4 M18 12H9',
  language: 'M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18 M3 12h18 M12 3c-3 3-3 15 0 18 M12 3c3 3 3 15 0 18',
};

// admin: shown to managers only (the server refuses their APIs to anyone else anyway)
const links = [
  { to: '/', label: 'nav.expenses', icon: icons.expenses, end: true },
  { to: '/form-builder', label: 'nav.formBuilder', icon: icons.formBuilder, admin: true },
  { to: '/process-modeller', label: 'nav.processModeller', icon: icons.processModeller, admin: true },
];

function Icon({ path }) {
  return <svg viewBox="0 0 24 24" aria-hidden="true"><path d={path} /></svg>;
}

/**
 * Full-height menu on the left: icons only; on hover or keyboard focus it widens over the page to show labels.
 * Pinned, it stays open and the page moves aside (App keeps that choice).
 */
export default function SideNav({ pinned, onTogglePinned }) {
  const { t, lang, setLang } = useI18n();
  const { me, isManager } = useSession();
  const shown = links.filter(l => !l.admin || isManager);
  const roles = me.roles.map(r => t(`roles.${r}`)).join(', ');

  return (
    <nav className={`sidenav${pinned ? ' pinned' : ''}`} aria-label="Main">
      {shown.map((l, n) => (
        <div key={l.to} className="sidenav-group">
          {n > 0 && l.admin && !shown[n - 1].admin && <div className="sep" />}
          <NavLink to={l.to} end={l.end} className="item" title={t(l.label)}>
            <Icon path={l.icon} /><span>{t(l.label)}</span>
          </NavLink>
        </div>
      ))}

      <div className="bottom">
        <label className="item lang" title={t('nav.language')}>
          <Icon path={icons.language} />
          <select value={lang} onChange={e => setLang(e.target.value)} aria-label={t('nav.language')}>
            {Object.entries(languages).map(([code, name]) => <option key={code} value={code}>{name}</option>)}
          </select>
        </label>

        <div className="item user" title={`${t('nav.signedInAs')} ${me.username} (${roles})`}>
          <span className="avatar" aria-hidden="true">{me.username.charAt(0)}</span>
          <span className="who"><b>{me.username}</b><small>{roles}</small></span>
          <button type="button" className="icon-btn" onClick={logout}
                  title={t('nav.logout')} aria-label={t('nav.logout')}>
            <Icon path={icons.logout} />
          </button>
        </div>

        <div className="sep" />
        <button type="button" className={`item pin${pinned ? ' pinned' : ''}`} aria-pressed={pinned}
                onClick={onTogglePinned} title={t(pinned ? 'nav.unpin' : 'nav.pin')}>
          <Icon path={icons.pin} /><span>{t(pinned ? 'nav.unpin' : 'nav.pin')}</span>
        </button>
      </div>
    </nav>
  );
}
