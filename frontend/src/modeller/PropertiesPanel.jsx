import { useState } from 'react';
import { Link } from 'react-router-dom';

// The side panel of the modeller: what the selected element is and does, edited with the server's lists
// (palette = GET /models/palette: groups, forms, actions, variables) instead of free text.
// It edits the diagram through bpmn-js commands, so every change can be undone and marks the model as changed.
// `revision` changes after every change to the diagram, so inputs that keep their own text start again from it.

function typeOf(element) {
  return element.type.replace('bpmn:', '');
}

export function panelTitle(element) {
  const type = typeOf(element);
  return type === 'Process' ? 'Process' : type.replace(/([a-z])([A-Z])/g, '$1 $2');
}

function Field({ label, children }) {
  return <div className="form-group mb-2"><div className="panel-label">{label}</div>{children}</div>;
}

function ConditionPanel({ element, palette, modeler, revision, onMessage }) {
  const modeling = modeler.get('modeling');
  const moddle = modeler.get('moddle');
  const bo = element.businessObject;
  const source = bo.sourceRef;
  const fromGateway = source.$type === 'bpmn:ExclusiveGateway';
  const body = bo.conditionExpression?.body || '';
  const isDefault = source.default === bo;

  const [variable, setVariable] = useState(palette.variables[0]?.name ?? '');
  const [op, setOp] = useState('true');
  const [value, setValue] = useState('');

  if (!fromGateway && !body) return <p className="text-muted mb-0">Conditions go on flows that leave an exclusive gateway.</p>;

  function setCondition(newBody) {
    if (source.default === bo) modeling.updateProperties(element.source, { default: undefined });
    modeling.updateProperties(element, {
      conditionExpression: newBody ? moddle.create('bpmn:FormalExpression', { body: newBody }) : undefined,
    });
  }

  function apply() {
    const raw = value.trim();
    if (op === 'true') return setCondition(`\${${variable}}`);
    if (op === 'false') return setCondition(`\${!${variable}}`);
    if (!raw) return onMessage('warning', 'Enter a value to compare with.');
    if (raw.includes("'")) return onMessage('warning', "Values can't contain a quote (').");
    const literal = /^-?\d+(\.\d+)?$/.test(raw) || raw === 'true' || raw === 'false' ? raw : `'${raw}'`;
    return setCondition(`\${${variable} ${op} ${literal}}`);
  }

  function makeDefault() {
    modeling.updateProperties(element, { conditionExpression: undefined });
    modeling.updateProperties(element.source, { default: bo });
  }

  return (
    <>
      <div className="panel-label">Condition</div>
      <p className="mb-2">
        {isDefault ? <><span className="badge badge-secondary">default flow</span> taken when no other condition is true</>
          : body ? <code className="expr">{body}</code> : <span className="text-muted">none</span>}
      </p>
      <div className="form-group mb-1">
        <select className="form-control form-control-sm" value={variable} onChange={e => setVariable(e.target.value)}>
          {palette.variables.map(v => <option key={v.name} value={v.name}>{v.name} ({v.source})</option>)}
        </select>
      </div>
      <div className="form-row mb-1">
        <div className="col-5">
          <select className="form-control form-control-sm" value={op} onChange={e => setOp(e.target.value)}>
            <option value="true">is true</option><option value="false">is false</option>
            {['==', '!=', '>', '>=', '<', '<='].map(o => <option key={o} value={o}>{o}</option>)}
          </select>
        </div>
        <div className="col-7">
          <input className="form-control form-control-sm" placeholder="value" value={value}
                 onChange={e => setValue(e.target.value)} />
        </div>
      </div>
      <button className="btn btn-sm btn-outline-primary mr-1" onClick={apply}>Set condition</button>
      {fromGateway && !isDefault && <button className="btn btn-sm btn-outline-secondary mr-1" onClick={makeDefault}>Make default</button>}
      {(body || isDefault) && <button className="btn btn-sm btn-link" onClick={() => setCondition(undefined)}>Clear</button>}
      <details className="mt-2">
        <summary>Edit as text</summary>
        <RawCondition key={`${element.id}:${revision}`} body={body} onApply={setCondition} />
        <p className="text-muted mt-1 mb-0">Variables, numbers, 'text', true/false, comparisons, and/or/!, parentheses. No method calls.</p>
      </details>
    </>
  );
}

function RawCondition({ body, onApply }) {
  const [raw, setRaw] = useState(body);
  return (
    <>
      <input className="form-control form-control-sm mt-1" value={raw} placeholder="${amount > 100}"
             onChange={e => setRaw(e.target.value)} />
      <button className="btn btn-sm btn-outline-primary mt-1" onClick={() => onApply(raw.trim())}>Apply</button>
    </>
  );
}

export default function PropertiesPanel({ modeler, element, palette, revision, onMessage }) {
  if (!element?.businessObject || !palette) return null;
  const modeling = modeler.get('modeling');
  const replace = modeler.get('bpmnReplace');
  const selection = modeler.get('selection');
  const bo = element.businessObject;
  const type = typeOf(element);

  const changeTo = newType => {
    const created = replace.replaceElement(element, { type: newType });
    if (created) selection.select(created);
  };

  return (
    <>
      {type === 'Process' && <><div className="panel-label">Process key</div><p><code>{bo.id}</code></p></>}

      {type !== 'Label' && (
        <Field label="Name">
          {/* Its own text while typing; written to the diagram when leaving the field or pressing Enter */}
          <input key={`${element.id}:${revision}`} className="form-control form-control-sm" defaultValue={bo.name || ''}
                 onBlur={e => { if ((e.target.value || undefined) !== bo.name) modeling.updateLabel(element, e.target.value || undefined); }}
                 onKeyDown={e => { if (e.key === 'Enter') e.target.blur(); }} />
        </Field>
      )}

      {type === 'Task' && (
        <>
          <p className="mb-1">What kind of step is this?</p>
          <button className="btn btn-sm btn-outline-primary mr-1" onClick={() => changeTo('bpmn:UserTask')}>User task</button>
          <button className="btn btn-sm btn-outline-primary" onClick={() => changeTo('bpmn:ServiceTask')}>Service task</button>
        </>
      )}

      {type === 'UserTask' && (() => {
        const formKey = bo.get('flowable:formKey') || '';
        return (
          <>
            <Field label="Group that works on it">
              <select className="form-control form-control-sm" value={bo.get('flowable:candidateGroups') || ''}
                      onChange={e => modeling.updateProperties(element, { 'flowable:candidateGroups': e.target.value || undefined })}>
                <option value="">(choose)</option>
                {palette.groups.map(g => <option key={g} value={g}>{g}</option>)}
              </select>
            </Field>
            <Field label="Form">
              <select className="form-control form-control-sm" value={formKey}
                      onChange={e => modeling.updateProperties(element, { 'flowable:formKey': e.target.value || undefined })}>
                <option value="">(choose)</option>
                {palette.forms.map(f => <option key={f.formKey} value={f.formKey}>{f.formKey}</option>)}
              </select>
              {formKey && <Link to={`/form-builder?key=${encodeURIComponent(formKey)}`} target="_blank">Edit forms in the form builder</Link>}
            </Field>
            <button className="btn btn-sm btn-link p-0" onClick={() => changeTo('bpmn:ServiceTask')}>Change to a service task</button>
          </>
        );
      })()}

      {type === 'ServiceTask' && (() => {
        const expr = bo.get('flowable:expression') || '';
        const known = palette.actions.find(a => a.expression === expr);
        return (
          <>
            <Field label="Action">
              <select className="form-control form-control-sm" value={known?.id ?? ''}
                      onChange={e => {
                        const action = palette.actions.find(a => a.id === e.target.value);
                        modeling.updateProperties(element, {
                          'flowable:expression': action?.expression, 'flowable:class': undefined,
                          'flowable:delegateExpression': undefined, 'flowable:type': undefined,
                        });
                      }}>
                <option value="">(choose)</option>
                {palette.actions.map(a => <option key={a.id} value={a.id}>{a.label}</option>)}
              </select>
            </Field>
            {known && (
              <p className="text-muted mb-2">
                Sets: {known.outputs.length ? known.outputs.map((o, i) => <span key={o}>{i > 0 && ', '}<code>{o}</code></span>) : 'nothing'}
              </p>
            )}
            {!known && expr && <p className="text-danger mb-2">Not an action: <code className="expr">{expr}</code></p>}
            <button className="btn btn-sm btn-link p-0" onClick={() => changeTo('bpmn:UserTask')}>Change to a user task</button>
          </>
        );
      })()}

      {type === 'ExclusiveGateway' && (
        <>
          <p className="mb-1">Takes <b>one</b> way out: the first flow whose condition is true, else the default flow.
            Select each outgoing flow to set its condition.</p>
          <button className="btn btn-sm btn-link p-0" onClick={() => changeTo('bpmn:ParallelGateway')}>
            Change to parallel (all ways at once)
          </button>
        </>
      )}
      {type === 'ParallelGateway' && (
        <>
          <p className="mb-1">Takes <b>all</b> ways out at once, and waits for all ways in.</p>
          <button className="btn btn-sm btn-link p-0" onClick={() => changeTo('bpmn:ExclusiveGateway')}>
            Change to exclusive (one way)
          </button>
        </>
      )}

      {type === 'SequenceFlow' && (
        <ConditionPanel key={element.id} element={element} palette={palette} modeler={modeler}
                        revision={revision} onMessage={onMessage} />
      )}
    </>
  );
}
