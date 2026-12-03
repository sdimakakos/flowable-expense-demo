import { lazy, Suspense, useEffect, useState } from 'react';
import { Route, Routes } from 'react-router-dom';
import { api } from './api';
import { useI18n } from './i18n';
import { SessionProvider, useSession } from './session';
import { useStoredState } from './useStoredState';
import SideNav from './SideNav';
import ExpensesPage from './pages/ExpensesPage';

// The two manager pages pull in Form.io's builder and bpmn-js: load them only when opened
const FormBuilderPage = lazy(() => import('./pages/FormBuilderPage'));
const ProcessModellerPage = lazy(() => import('./pages/ProcessModellerPage'));

/** Routes for managers only. The server guards the same pages and their APIs (SecurityConfig). */
function ManagersOnly({ children }) {
  const { t } = useI18n();
  const { isManager } = useSession();
  return isManager ? children : <div className="container py-4"><div className="alert alert-warning">{t('managersOnly')}</div></div>;
}

export default function App() {
  const { t } = useI18n();
  const [me, setMe] = useState(null);
  const [error, setError] = useState(null);
  const [pinned, setPinned] = useStoredState('sidenavPinned', false);

  useEffect(() => {
    api('GET', '/me').then(setMe).catch(e => setError(e.message));
  }, []);

  if (!me) return <p className="m-4">{error ? <span className="text-danger">{error}</span> : t('loading')}</p>;

  const loading = <p className="m-4">{t('loading')}</p>;
  return (
    <SessionProvider value={me}>
      <SideNav pinned={pinned} onTogglePinned={() => setPinned(p => !p)} />
      <main className={`app-main${pinned ? ' pinned' : ''}`}>
        <Suspense fallback={loading}>
          <Routes>
            <Route path="/" element={<ExpensesPage />} />
            <Route path="/form-builder" element={<ManagersOnly><FormBuilderPage /></ManagersOnly>} />
            <Route path="/process-modeller" element={<ManagersOnly><ProcessModellerPage /></ManagersOnly>} />
            <Route path="*" element={<ExpensesPage />} />
          </Routes>
        </Suspense>
      </main>
    </SessionProvider>
  );
}
