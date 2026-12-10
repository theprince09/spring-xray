import { test } from 'node:test';
import assert from 'node:assert/strict';
import { defaultGrouped, groupGraph, pkgGroupId, bandGroupId, BIG_MAP, GROUP_BAND_OVER } from './grouping.js';
import { layoutStrata } from './strataLayout.js';

const cls = (id, kind, pkg) => ({ id, name: id.split('.').pop(), kind, packageName: pkg });

function bigMap() {
  const nodes = [cls('a.App', 'APPLICATION', 'a')];
  for (let i = 0; i < 60; i++) nodes.push(cls(`a.web.C${i}`, 'CONTROLLER', 'a.web'));
  for (let i = 0; i < 100; i++) nodes.push(cls(`a.svc${i % 5}.S${i}`, 'SERVICE', `a.svc${i % 5}`));
  nodes.push(cls('a.one.Lonely', 'SERVICE', 'a.one'), cls('a.two.A', 'SERVICE', 'a.two'), cls('a.two.B', 'SERVICE', 'a.two'));
  return nodes;
}

test('only crowded layers of a big map start grouped', () => {
  const nodes = bigMap();
  assert.ok(nodes.length > BIG_MAP);
  assert.deepEqual([...defaultGrouped(nodes)].sort(), ['service', 'web']);
  assert.deepEqual([...defaultGrouped(nodes.slice(0, GROUP_BAND_OVER))], []);
});

test('packages become boxes, small packages keep their classes, edges merge', () => {
  const nodes = bigMap();
  const edges = [
    { from: 'a.web.C0', to: 'a.svc0.S0', type: 'INJECTS' },
    { from: 'a.web.C1', to: 'a.svc0.S5', type: 'INJECTS' },
    { from: 'a.svc0.S0', to: 'a.svc0.S5', type: 'INJECTS' }, // inside one package: dropped
    { from: 'a.web.C2', to: 'a.two.A', type: 'INJECTS' },
  ];
  const g = groupGraph(nodes, edges, { grouped: new Set(['web', 'service']), collapsed: new Set(), open: new Set() });
  const ids = g.nodes.map((n) => n.id);
  assert.ok(ids.includes(pkgGroupId('web', 'a.web')));
  assert.ok(ids.includes(pkgGroupId('service', 'a.svc0')));
  assert.ok(ids.includes('a.one.Lonely') && ids.includes('a.two.A'), 'packages under the minimum stay as classes');
  assert.ok(ids.includes('a.App'), 'layers that are not grouped are untouched');
  const merged = g.edges.find((e) => e.from === pkgGroupId('web', 'a.web') && e.to === pkgGroupId('service', 'a.svc0'));
  assert.equal(merged.count, 2);
  assert.equal(g.edges.length, 2);
  assert.equal(g.memberOf.get('a.web.C7'), pkgGroupId('web', 'a.web'));
});

test('an opened package shows its classes; a collapsed layer is one box', () => {
  const nodes = bigMap();
  const g = groupGraph(nodes, [], {
    grouped: new Set(['service']),
    collapsed: new Set(['web']),
    open: new Set([pkgGroupId('service', 'a.svc1')]),
  });
  const ids = new Set(g.nodes.map((n) => n.id));
  assert.ok(ids.has('a.svc1.S1'));
  assert.ok(!ids.has(pkgGroupId('service', 'a.svc1')));
  const web = g.nodes.find((n) => n.id === bandGroupId('web'));
  assert.equal(web.count, 60);
  assert.equal(web.group, 'band');
});

test('grouped nodes still lay out in their layer', () => {
  const nodes = bigMap();
  const g = groupGraph(nodes, [], { grouped: new Set(['web', 'service']), collapsed: new Set(), open: new Set() });
  const { placed, bands } = layoutStrata(g.nodes, g.edges, { showOther: false });
  assert.equal(placed.length, g.nodes.length);
  assert.deepEqual(bands.map((b) => b.id), ['entry', 'web', 'service']);
});
