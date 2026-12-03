import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import BpmnModeler from 'bpmn-js/lib/Modeler';
import 'bpmn-js/dist/assets/diagram-js.css';
import 'bpmn-js/dist/assets/bpmn-js.css';
import 'bpmn-js/dist/assets/bpmn-font/css/bpmn.css';
import '../modeller/modeller.css';
import { api } from '../api';
import { FLOWABLE_MODDLE, KEY_PATTERN, newModelXml } from '../modeller/flowable';
import PropertiesPanel, { panelTitle } from '../modeller/PropertiesPanel';

// bpmn-js (bpmn.io) draws and edits the BPMN; the server checks and deploys it (ProcessModelController).

const stamp = value => String(value ?? '').replace('T', ' ').slice(0, 16);

function modelNotes(m) {
  if (m.isNew) return 'new';
  return [m.latestVersion ? `v${m.latestVersion}` : 'not published', m.hasDraft ? 'draft' : null].filter(Boolean).join(', ');
}

export default function ProcessModellerPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const canvasHost = useRef(null);
  const modelerRef = useRef(null);
  const dirty = useRef(false);
  const marked = useRef([]);

  const [ready, setReady] = useState(false);       // bpmn-js created
  const [palette, setPalette] = useState(null);    // GET /models/palette
  const [models, setModels] = useState([]);
  const [currentKey, setCurrentKey] = useState(null);
  const [info, setInfo] = useState('');
  const [message, setMessage] = useState(null);    // { type, text }
  const [problems, setProblems] = useState([]);
  const [publications, setPublications] = useState(null);
  const [selected, setSelected] = useState([]);
  const [revision, setRevision] = useState(0);     // bumped on every diagram change, to redraw the panel
  const [newKey, setNewKey] = useState('');

  const showMessage = useCallback((type, text) => setMessage(text ? { type, text } : null), []);

  // ---------------------------------------------------------------- bpmn-js, created once for this page
  useEffect(() => {
    const modeler = new BpmnModeler({
      container: canvasHost.current,
      keyboard: { bindTo: document },
      moddleExtensions: { flowable: FLOWABLE_MODDLE },
    });
    modelerRef.current = modeler;
    modeler.on('commandStack.changed', () => { dirty.current = true; setRevision(r => r + 1); });
    modeler.on('selection.changed', e => setSelected(e.newSelection));
    // The canvas changes size with the window and when the side menu is pinned
    const resize = new ResizeObserver(() => modeler.get('canvas').resized());
    resize.observe(canvasHost.current);
    setReady(true);
    return () => {
      resize.disconnect();
      modeler.destroy();
      modelerRef.current = null;
    };
  }, []);

  // ---------------------------------------------------------------- loading
  const loadModels = useCallback(async () => {
    const list = await api('GET', '/models');
    setModels(list);
    return list;
  }, []);

  const loadPublications = useCallback(async key => {
    setPublications(key ? await api('GET', `/models/${encodeURIComponent(key)}/publications`) : null);
  }, []);

  /** Show a model: the saved draft or latest published version, or the given XML for a new one. */
  const openModel = useCallback(async (key, xml) => {
    const modeler = modelerRef.current;
    let text;
    if (xml === undefined) {
      const model = await api('GET', `/models/${encodeURIComponent(key)}`);
      xml = model.xml;
      text = model.source === 'draft'
        ? `Draft by ${model.draftUpdatedBy}, ${stamp(model.draftUpdatedAt)}`
          + (model.publishedVersion ? ` · published v${model.publishedVersion}` : ' · not published')
        : `Published v${model.publishedVersion}`;
    } else {
      text = 'New, not saved';
    }
    setCurrentKey(key);
    setSearchParams({ key }, { replace: true });
    showMessage(null);
    setProblems([]);
    try {
      const { warnings } = await modeler.importXML(xml);
      if (warnings.length) console.warn('bpmn-js import warnings', warnings);
      modeler.get('canvas').zoom('fit-viewport', 'auto');
    } catch (e) {
      showMessage('danger', `Can't show this model: ${e.message}. A process deployed without a diagram (bpmndi) can't be opened here.`);
    }
    setInfo(text);
    dirty.current = false;
    setSelected([]);
    setRevision(r => r + 1);
    await loadPublications(key);
  }, [loadPublications, setSearchParams, showMessage]);

  const fail = useCallback(e => {
    const list = e.body?.problems;
    if (list) { setProblems(list); showMessage('danger', `Refused: ${list.length} problem(s), see the list.`); }
    else showMessage('danger', e.body?.message || e.message);
  }, [showMessage]);

  // Start: the palette, the list, and the model from ?key=... (else expenseApproval)
  useEffect(() => {
    if (!ready) return;
    (async () => {
      try {
        setPalette(await api('GET', '/models/palette'));
        const list = await loadModels();
        const wanted = searchParams.get('key') || 'expenseApproval';
        const key = list.some(m => m.key === wanted) ? wanted : list[0]?.key;
        if (key) await openModel(key);
      } catch (e) { fail(e); }
    })();
  }, [ready]);

  // ---------------------------------------------------------------- problems: outlined in red on the diagram
  useEffect(() => {
    const modeler = modelerRef.current;
    if (!modeler) return;
    const canvas = modeler.get('canvas');
    const registry = modeler.get('elementRegistry');
    marked.current.forEach(id => { if (registry.get(id)) canvas.removeMarker(id, 'has-problem'); });
    marked.current = [...new Set(problems.map(p => p.elementId).filter(id => id && registry.get(id)))];
    marked.current.forEach(id => canvas.addMarker(id, 'has-problem'));
  }, [problems]);

  function selectProblem(p) {
    const modeler = modelerRef.current;
    const el = p.elementId && modeler.get('elementRegistry').get(p.elementId);
    if (!el) return;
    modeler.get('selection').select(el);
    modeler.get('canvas').scrollToElement?.(el);
  }

  function elementLabel(id) {
    const el = modelerRef.current?.get('elementRegistry').get(id);
    return el?.businessObject?.name || id;
  }

  // ---------------------------------------------------------------- toolbar
  const currentXml = async () => (await modelerRef.current.saveXML({ format: true })).xml;
  const keyPath = () => `/models/${encodeURIComponent(currentKey)}`;

  async function choose(key) {
    if (dirty.current && !window.confirm('Discard the unsaved changes?')) return;
    try { await openModel(key); } catch (e) { fail(e); }
  }

  async function createNew() {
    const key = newKey.trim();
    if (!KEY_PATTERN.test(key)) return showMessage('warning', "Process key: starts with a letter, then letters, digits, '_' or '-'.");
    if (models.some(m => m.key === key)) return showMessage('warning', `'${key}' exists already: choose it in the list.`);
    if (dirty.current && !window.confirm('Discard the unsaved changes?')) return undefined;
    setModels(list => [...list, { key, isNew: true }]);
    setNewKey('');
    return openModel(key, newModelXml(key));
  }

  async function saveDraft() {
    try {
      const res = await api('PUT', keyPath(), await currentXml());
      dirty.current = false;
      setProblems(res.problems);
      showMessage(res.problems.length ? 'warning' : 'success',
        res.problems.length ? `Draft saved. ${res.problems.length} problem(s) to fix before publishing.` : 'Draft saved. Ready to publish.');
      await loadModels();
      setInfo('Draft saved');
    } catch (e) { fail(e); }
  }

  async function validate() {
    try {
      const res = await api('POST', `${keyPath()}/validate`, await currentXml());
      setProblems(res.problems);
      showMessage(res.problems.length ? 'warning' : 'success',
        res.problems.length ? `${res.problems.length} problem(s).` : 'No problems: ready to publish.');
    } catch (e) { fail(e); }
  }

  async function publish() {
    if (!window.confirm(`Publish '${currentKey}' as a new version? New instances will use it.`)) return;
    try {
      const res = await api('POST', `${keyPath()}/publish`, await currentXml());
      await loadModels();
      await openModel(currentKey);
      showMessage('success', `Published version ${res.version}.`);
    } catch (e) { fail(e); }
  }

  async function discardDraft() {
    if (!window.confirm('Discard the saved draft and go back to the published version?')) return;
    try {
      await api('DELETE', `${keyPath()}/draft`);
      const list = await loadModels();
      dirty.current = false;
      // A model that was never published is gone with its draft: show the first one instead
      const key = list.some(m => m.key === currentKey) ? currentKey : list[0]?.key;
      if (key) await openModel(key);
    } catch (e) { fail(e); }
  }

  async function download() {
    const blob = new Blob([await currentXml()], { type: 'application/xml' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = `${currentKey}.bpmn20.xml`;
    a.click();
    URL.revokeObjectURL(a.href);
  }

  // ---------------------------------------------------------------- page
  const modeler = modelerRef.current;
  // Before a model is imported, the root is a placeholder without a BPMN element
  const candidate = modeler && (selected.length === 1 ? selected[0] : modeler.get('canvas').getRootElement());
  const panelElement = candidate?.businessObject ? candidate : null;

  return (
    <div className="container-fluid px-4">
      <h1 className="page-title">Process modeller</h1>
      <div className="form-inline mb-2">
        <label className="mr-2" htmlFor="processKey">Process</label>
        <select id="processKey" className="form-control form-control-sm mr-2" value={currentKey ?? ''}
                onChange={e => choose(e.target.value)}>
          {models.map(m => <option key={m.key} value={m.key}>{m.key} ({modelNotes(m)})</option>)}
        </select>
        <input className="form-control form-control-sm mr-1" placeholder="newProcessKey" style={{ width: '11rem' }}
               value={newKey} onChange={e => setNewKey(e.target.value)} aria-label="New process key" />
        <button className="btn btn-sm btn-outline-secondary mr-3" onClick={createNew}>New</button>
        <span className="text-muted small mr-3">{info}</span>
        <button className="btn btn-sm btn-outline-primary mr-1" onClick={saveDraft} disabled={!currentKey}>Save draft</button>
        <button className="btn btn-sm btn-outline-secondary mr-1" onClick={validate} disabled={!currentKey}>Validate</button>
        <button className="btn btn-sm btn-primary mr-1" onClick={publish} disabled={!currentKey}>Publish</button>
        <button className="btn btn-sm btn-outline-danger mr-1" onClick={discardDraft} disabled={!currentKey}>Discard draft</button>
        <button className="btn btn-sm btn-link" onClick={download} disabled={!currentKey}>Download BPMN</button>
      </div>

      {message && <div className={`alert alert-${message.type} py-2`}>{message.text}</div>}

      <div className="row">
        <div className="col-lg-9 mb-3"><div className="modeller-canvas" ref={canvasHost}></div></div>
        <div className="col-lg-3">
          <div className="card mb-3">
            <div className="card-header"><strong>{panelElement ? panelTitle(panelElement) : 'Process'}</strong></div>
            <div className="card-body p-2 small">
              {modeler && (
                <PropertiesPanel key={panelElement?.id} modeler={modeler} element={panelElement} palette={palette}
                                 revision={revision} onMessage={showMessage} />
              )}
            </div>
          </div>
          <div className="card mb-3">
            <div className="card-header"><strong>Problems</strong></div>
            <div className="card-body p-2 small">
              <ul className="problems pl-3 mb-0">
                {problems.length === 0
                  ? <li className="text-muted none">None found yet. Validate to check.</li>
                  : problems.map((p, i) => (
                    <li key={i} onClick={() => selectProblem(p)}>
                      {p.elementId && <><b>{elementLabel(p.elementId)}</b>: </>}{p.message}
                    </li>
                  ))}
              </ul>
            </div>
          </div>
          <div className="card mb-3">
            <div className="card-header"><strong>Published versions</strong></div>
            <div className="card-body p-2 small">
              {publications && (publications.length
                ? <ul className="pl-3 mb-0">{publications.map(p => <li key={p.version}>v{p.version}: {p.publishedBy}, {stamp(p.publishedAt)}</li>)}</ul>
                : <p className="text-muted mb-0">Not published from the modeller yet (versions deployed at startup aren't listed).</p>)}
            </div>
          </div>
          <div className="card mb-3">
            <div className="card-header"><strong>How it works</strong></div>
            <div className="card-body p-2 small">
              <p className="mb-2">Draw with start/end events, tasks and gateways. Make each task a <b>user task</b>
                {' '}(a group and a Form.io form) or a <b>service task</b> (one of the actions the platform provides).
                When a gateway has several ways out, make one the <b>default</b> (taken when nothing else matches)
                and give each of the others a condition.</p>
              <p className="mb-2"><b>Publish</b> checks the model on the server and deploys it as a new version:
                new expenses use it, running ones finish on the version they started with.</p>
              <p className="mb-0">The demo starts <code>expenseApproval</code> when an expense is submitted;
                other process keys are deployed but nothing starts them yet.</p>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
