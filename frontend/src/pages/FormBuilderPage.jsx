import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Formio } from 'formiojs';
import 'formiojs/dist/formio.full.min.css';
import { api } from '../api';

// Form.io builder (MIT). Saves each design as a new version: PUT /forms/{key}; the server checks it (FormDefinitionService).

function keyNotes(k) {
  return [k.latestVersion ? `v${k.latestVersion}` : k.builtIn ? 'built-in' : 'new',
          k.usedInBpmn ? null : 'not in BPMN'].filter(Boolean).join(', ');
}

const codes = list => list.map((v, i) => <span key={v}>{i > 0 && ', '}<code>{v}</code></span>);

function Requirements({ req }) {
  if (!req) return null;
  if (!req.usedInBpmn) {
    return <p className="text-muted mb-0">No user task in the BPMN uses this key yet, so no task will show this form.</p>;
  }
  return (
    <>
      <p className="mb-2">
        {req.processReads.length
          ? <>The process decides what happens next with {codes(req.processReads)}: each needs a <b>required</b>,
              not Disabled field with that Property Name.</>
          : 'The process reads no form values right after this task.'}
      </p>
      <p className="mb-0">Set by the server, so <b>Disabled</b> if shown: {codes(req.serverOwned)}.</p>
    </>
  );
}

function Messages({ message }) {
  if (!message || !message.lines.length) return null;
  return (
    <div className={`alert alert-${message.type}`}>
      {message.lines.map((line, i) => <div key={i}>{line}</div>)}
    </div>
  );
}

export default function FormBuilderPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [keys, setKeys] = useState([]);
  const [currentKey, setCurrentKey] = useState(null);
  const [requirements, setRequirements] = useState(null);
  const [version, setVersion] = useState(null);   // the design version being edited (0 = built-in default)
  const [message, setMessage] = useState(null);
  const host = useRef(null);
  const builder = useRef(null);

  const loadKeys = useCallback(async () => {
    const list = await api('GET', '/forms');
    setKeys(list);
    return list;
  }, []);

  // Start: the key from ?key=..., else the first one
  useEffect(() => {
    loadKeys()
      .then(list => {
        const wanted = searchParams.get('key');
        setCurrentKey(list.some(k => k.formKey === wanted) ? wanted : list[0]?.formKey ?? null);
      })
      .catch(e => setMessage({ type: 'danger', lines: [e.message] }));
  }, []);

  // Open the chosen key in the builder
  useEffect(() => {
    if (!currentKey) return undefined;
    let cancelled = false;
    let created = null;
    setMessage(null);
    (async () => {
      try {
        const req = await api('GET', `/forms/${currentKey}/requirements`);
        // Start from the latest design, or an empty form when the key has none yet
        let design = { version: 0, schema: { display: 'form', components: [] } };
        try { design = await api('GET', `/forms/${currentKey}`); } catch (e) { /* 404: new form */ }
        if (cancelled) return;
        setRequirements(req);
        setVersion(design.version);
        created = await Formio.builder(host.current, design.schema, {});
        if (cancelled) { created.destroy(); return; }
        builder.current = created;
      } catch (e) {
        if (!cancelled) setMessage({ type: 'danger', lines: [e.message] });
      }
    })();
    return () => {
      cancelled = true;
      if (created) created.destroy();
      builder.current = null;
      if (host.current) host.current.innerHTML = '';
    };
  }, [currentKey]);

  function choose(key) {
    setCurrentKey(key);
    setSearchParams({ key }, { replace: true });
  }

  async function save() {
    if (!builder.current) return;
    try {
      const r = await api('PUT', `/forms/${currentKey}`, builder.current.schema);
      await loadKeys();
      setVersion(r.version);
      setMessage({
        type: r.warnings.length ? 'warning' : 'success',
        lines: [`Saved ${r.formKey} v${r.version}. Tasks created from now on use it; tasks already waiting keep their version.`,
                ...r.warnings],
      });
    } catch (e) {
      const errors = e.body?.errors;
      if (errors?.length) setMessage({ type: 'danger', lines: ['Not saved:', ...errors] });
      else setMessage({ type: 'danger', lines: [e.status === 403 ? 'Only managers can save forms.' : e.message] });
    }
  }

  return (
    <div className="container-fluid px-4">
      <h1 className="page-title">Form builder</h1>
      <div className="form-inline mb-3">
        <label className="mr-2" htmlFor="formKey">Form key</label>
        <select id="formKey" className="form-control form-control-sm mr-3" value={currentKey ?? ''}
                onChange={e => choose(e.target.value)}>
          {keys.map(k => <option key={k.formKey} value={k.formKey}>{k.formKey} ({keyNotes(k)})</option>)}
        </select>
        <span className="text-muted mr-3">
          {version === null ? '' : version ? `editing v${version}` : 'editing the built-in default'}
        </span>
        <button className="btn btn-sm btn-primary" onClick={save} disabled={!currentKey}>Save as new version</button>
      </div>

      <Messages message={message} />

      <div className="row">
        <div className="col-lg-9 mb-3"><div className="bg-white border p-3" ref={host}></div></div>
        <div className="col-lg-3">
          <div className="card mb-3">
            <div className="card-header"><strong>What the process needs</strong></div>
            <div className="card-body p-2 small"><Requirements req={requirements} /></div>
          </div>
          <div className="card mb-3">
            <div className="card-header"><strong>This design is the form</strong></div>
            <div className="card-body p-2 small">
              <p className="mb-2">The server checks every submission against this design: a field's <b>Property Name</b>
                {' '}(API tab) becomes a process variable, <b>Required</b>, <b>Disabled</b> (= read-only) and the
                validation settings are enforced on the server too.</p>
              <p className="mb-1">Supported:</p>
              <ul className="pl-3 mb-2">
                <li>Text field, Text area, Email, Phone, URL, Date/Time, Number, Currency, Checkbox, Radio, Select (values listed in the form)</li>
                <li>Radio / Select <b>Data Type</b>: Boolean or Number to store true/false or a number</li>
                <li>Validation: Required, Min/Max length, Min/Max, Regular expression, <b>JSONLogic</b> rules
                  (operators: var, if, and, or, !, ==, !=, ===, !==, &lt;, &lt;=, &gt;, &gt;=, in)</li>
                <li>Layout: panels, columns, tables, tabs</li>
              </ul>
              <p className="mb-0">Not supported (saving is refused): custom JavaScript, conditional show/hide,
                calculated values, multiple values, other field types.</p>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
