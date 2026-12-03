import { useCallback, useEffect, useRef, useState } from 'react';
import { Formio } from 'formiojs';
import 'formiojs/dist/formio.full.min.css';
import { api, ApiError } from '../api';
import { formatAmount, formatDate, formioI18n, useI18n } from '../i18n';
import { useSession } from '../session';

// 1. Submit a new expense -> POST /expenses (the employee is the logged-in user)
function SubmitForm({ types, onSubmitted, onError }) {
  const { t } = useI18n();
  const [expenseType, setExpenseType] = useState('');
  const [amount, setAmount] = useState('');
  const [description, setDescription] = useState('');

  async function submit(e) {
    e.preventDefault();
    try {
      await api('POST', '/expenses', { expenseType, amount: Number(amount), description });
      setExpenseType(''); setAmount(''); setDescription('');
      onSubmitted();
    } catch (err) {
      onError(err);
    }
  }

  return (
    <section className="card mb-3">
      <div className="card-body">
        <h2 className="h5 card-title">{t('submitTitle')}</h2>
        <form className="form-inline" onSubmit={submit}>
          <select className="form-control mr-2 mb-2" value={expenseType} onChange={e => setExpenseType(e.target.value)}
                  required aria-label={t('type')}>
            <option value="" disabled>{t('chooseType')}</option>
            {types.map(code => <option key={code} value={code}>{t(`expenseType.${code}`)}</option>)}
          </select>
          <input className="form-control mr-2 mb-2" placeholder={t('amount')} aria-label={t('amount')}
                 type="number" min="0" step="0.01" value={amount} onChange={e => setAmount(e.target.value)} required />
          <input className="form-control mr-2 mb-2" placeholder={t('description')} aria-label={t('description')}
                 value={description} onChange={e => setDescription(e.target.value)} required />
          <button type="submit" className="btn btn-primary mb-2">{t('submit')}</button>
        </form>
        <small className="text-muted">{t('submitHint')}</small>
      </div>
    </section>
  );
}

// 2a. A task's Form.io form. The design is the only description of the form; the server checks it too.
//   GET /tasks/{id}/form  -> the task's design (the version pinned when the task was created),
//                            the current values, and which keys may be sent back
//   POST /tasks/{id}/form -> the editable values; the server checks them against the same design and completes the task
function TaskForm({ taskId, onDone, onError }) {
  const { lang } = useI18n();
  const host = useRef(null);
  // The latest callbacks, without re-creating the form when the parent re-renders
  const callbacks = useRef({ onDone, onError });
  callbacks.current = { onDone, onError };

  useEffect(() => {
    let form = null;
    let cancelled = false;
    (async () => {
      try {
        const view = await api('GET', `/tasks/${taskId}/form`);
        if (cancelled) return;
        const created = await Formio.createForm(host.current, view.schema, { language: lang, i18n: formioI18n });
        if (cancelled) { created.destroy(); return; }
        form = created;
        form.submission = { data: view.data };   // pre-filled with the process variables

        form.on('submit', async submission => {
          // Send only the editable fields; read-only ones and the button stay out
          const values = {};
          view.editable.forEach(key => {
            const v = submission.data[key];
            if (v !== undefined && v !== null && v !== '') values[key] = v;
          });
          try {
            await api('POST', `/tasks/${taskId}/form`, values);
            callbacks.current.onDone();
          } catch (e) {
            callbacks.current.onError(e);
          }
        });
      } catch (e) {
        if (!cancelled) callbacks.current.onError(e);
      }
    })();
    return () => {
      cancelled = true;
      if (form) form.destroy();
      if (host.current) host.current.innerHTML = '';
    };
  }, [taskId, lang]);

  return <div className="border rounded bg-light p-3 mt-3" ref={host}></div>;
}

// 2. Manager inbox -> GET /tasks?group=managers, POST /tasks/{id}/complete (quick approve) or the task's form.
//    Rejecting needs a reason (a rule in the form design), so it is done in the form.
function ManagerTasks({ tasks, onDecide, onFormDone, onError }) {
  const { t, lang } = useI18n();
  const [openTaskId, setOpenTaskId] = useState(null);
  const openTask = tasks.find(task => task.taskId === openTaskId);
  return (
    <section className="card mb-3">
      <div className="card-body">
        <h2 className="h5 card-title">{t('managerTasks')} ({tasks.length})</h2>
        {tasks.length === 0 ? <p className="mb-0">{t('noTasks')}</p> : (
          <div className="table-responsive">
            <table className="table table-sm mb-0">
              <thead><tr>
                <th>{t('employee')}</th><th>{t('type')}</th><th className="td-num">{t('amount')}</th>
                <th>{t('description')}</th><th></th>
              </tr></thead>
              <tbody>
                {tasks.map(task => {
                  const x = task.expense;   // null for tasks started before the expense table existed
                  const isOpen = openTaskId === task.taskId;
                  return (
                    <tr key={task.taskId}>
                      <td>{x?.employee ?? '—'}</td>
                      <td>{x ? t(`expenseType.${x.expenseType}`) : '—'}</td>
                      <td className="td-num">{x ? formatAmount(x.amount, lang) : '—'}</td>
                      <td>{x?.description ?? ''}</td>
                      <td className="text-right text-nowrap">
                        <button className="btn btn-sm btn-success mr-1" onClick={() => onDecide(task.taskId, true)}>
                          {t('approve')}
                        </button>
                        <button className="btn btn-sm btn-outline-secondary"
                                onClick={() => setOpenTaskId(isOpen ? null : task.taskId)}>
                          {isOpen ? t('closeForm') : t('openForm')}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
        {openTask && (
          <TaskForm key={openTask.taskId} taskId={openTask.taskId}
                    onDone={() => { setOpenTaskId(null); onFormDone(); }} onError={onError} />
        )}
      </div>
    </section>
  );
}

const statusClass = { APPROVED: 'text-success font-weight-bold', REJECTED: 'text-danger font-weight-bold' };

// 3. Expenses from the expense table -> GET /expenses (employees: own; managers: all)
function ExpenseList({ expenses, isManager }) {
  const { t, lang } = useI18n();
  return (
    <section className="card mb-3">
      <div className="card-body">
        <h2 className="h5 card-title">{isManager ? t('allExpenses') : t('myExpenses')} ({expenses.length})</h2>
        {expenses.length === 0 ? <p className="mb-0">{t('nothingYet')}</p> : (
          <div className="table-responsive">
            <table className="table table-sm mb-0">
              <thead><tr>
                {isManager && <th>{t('employee')}</th>}
                <th>{t('type')}</th><th className="td-num">{t('amount')}</th><th>{t('description')}</th>
                <th>{t('submitted')}</th><th>{t('status')}</th><th>{t('decidedBy')}</th>
              </tr></thead>
              <tbody>
                {expenses.map(x => (
                  <tr key={x.id}>
                    {isManager && <td>{x.employee}</td>}
                    <td>{t(`expenseType.${x.expenseType}`)}</td>
                    <td className="td-num">{formatAmount(x.amount, lang)}</td>
                    <td>{x.description}</td>
                    <td>{formatDate(x.createdAt, lang)}</td>
                    <td className={statusClass[x.status] || ''}>{t(`expenseStatus.${x.status}`)}</td>
                    <td className="text-muted">{x.decidedBy ?? (x.status === 'SUBMITTED' ? '' : t('auto'))}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </section>
  );
}

export default function ExpensesPage() {
  const { t } = useI18n();
  const { isManager, isEmployee } = useSession();

  // Only copies of what the backend returned
  const [types, setTypes] = useState([]);
  const [expenses, setExpenses] = useState([]);
  const [tasks, setTasks] = useState([]);
  const [error, setError] = useState(null);

  // Keep the error in a form that is translated when shown, so it follows a language change
  const showError = useCallback(e => {
    setError(e instanceof ApiError && e.status === 403 ? { key: 'notAllowed' } : { key: 'requestFailed', detail: e.message });
  }, []);

  const refresh = useCallback(async () => {
    try {
      if (isManager) setTasks(await api('GET', '/tasks?group=managers'));
      setExpenses(await api('GET', '/expenses'));
      setError(null);
    } catch (e) {
      showError(e);
    }
  }, [isManager, showError]);

  useEffect(() => {
    api('GET', '/expense-types').then(setTypes).catch(showError);
    refresh();
  }, [refresh, showError]);

  async function handleDecide(taskId, approved) {
    try {
      await api('POST', `/tasks/${taskId}/complete`, { approved });
      await refresh();
    } catch (e) {
      showError(e);
    }
  }

  return (
    <div className="container" style={{ maxWidth: 960 }}>
      <h1 className="page-title">{t('title')}</h1>
      {error && <div className="alert alert-danger">{t(error.key)}{error.detail ? `: ${error.detail}` : ''}</div>}
      {isEmployee && <SubmitForm types={types} onSubmitted={refresh} onError={showError} />}
      {isManager && <ManagerTasks tasks={tasks} onDecide={handleDecide} onFormDone={refresh} onError={showError} />}
      <ExpenseList expenses={expenses} isManager={isManager} />
    </div>
  );
}
