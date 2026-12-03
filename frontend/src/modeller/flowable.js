// The flowable:* attributes the demo uses, so bpmn-js reads and writes them as properties
export const FLOWABLE_MODDLE = {
  name: 'Flowable', uri: 'http://flowable.org/bpmn', prefix: 'flowable', xml: { tagAlias: 'lowerCase' }, associations: [],
  types: [
    { name: 'UserTaskAttrs', isAbstract: true, extends: ['bpmn:UserTask'], properties: [
      { name: 'formKey', isAttr: true, type: 'String' },
      { name: 'candidateGroups', isAttr: true, type: 'String' },
      { name: 'assignee', isAttr: true, type: 'String' } ] },
    { name: 'ServiceTaskAttrs', isAbstract: true, extends: ['bpmn:ServiceTask'], properties: [
      { name: 'expression', isAttr: true, type: 'String' },
      { name: 'class', isAttr: true, type: 'String' },
      { name: 'delegateExpression', isAttr: true, type: 'String' },
      { name: 'type', isAttr: true, type: 'String' } ] },
    { name: 'StartEventAttrs', isAbstract: true, extends: ['bpmn:StartEvent'], properties: [
      { name: 'formKey', isAttr: true, type: 'String' } ] },
  ],
};

export const KEY_PATTERN = /^[A-Za-z][A-Za-z0-9_-]{0,63}$/;

/** A new process: one start event, with a diagram so the modeller can show it. */
export function newModelXml(key) {
  return `<?xml version="1.0" encoding="UTF-8"?>
<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
             xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
             xmlns:omgdc="http://www.omg.org/spec/DD/20100524/DC"
             xmlns:flowable="http://flowable.org/bpmn"
             targetNamespace="http://example.com/expenses">
  <process id="${key}" name="${key}" isExecutable="true">
    <startEvent id="start" name="Start"/>
  </process>
  <bpmndi:BPMNDiagram id="${key}_diagram">
    <bpmndi:BPMNPlane id="${key}_plane" bpmnElement="${key}">
      <bpmndi:BPMNShape id="start_di" bpmnElement="start"><omgdc:Bounds x="100" y="180" width="36" height="36"/></bpmndi:BPMNShape>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</definitions>`;
}
