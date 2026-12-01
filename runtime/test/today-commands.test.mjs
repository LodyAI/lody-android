import test from 'node:test';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {build} from 'esbuild';
import {todayCommands} from '../src/today-commands.mjs';
const nodeRequire = createRequire(import.meta.url);

function fixture() {
 const calls = [];
 const runtime = {
  todayListDates: async a => { calls.push(['listDates', a]); return {dates: ['2026-11-30']}; },
  todayOpenPage: async a => { calls.push(['openPage', a]); return {date: a.date, visible: [], rootIds: [], canUndo: false, canRedo: false, syncState: 'live'}; },
  todayClosePage: async a => { calls.push(['closePage', a]); return {closed: true}; },
  todayCloseAll: async a => { calls.push(['closeAll', a]); return {closed: true}; },
  todayGetSubtree: async a => { calls.push(['getSubtree', a]); return {date: a.date, root: null, visible: [], breadcrumbs: []}; },
  todayCommand: async a => { calls.push(['command', a]); return {date: a.date, visible: [], rootIds: [], canUndo: true, canRedo: false, syncState: 'live'}; },
  todayExtract: async a => { calls.push(['extract', a]); return {markdown: '- Hi', plain: 'Hi', breadcrumb: ''}; },
  todayAppendSession: async a => { calls.push(['appendSession', a]); return {date: a.date, nodeId: 'n1', visible: [], rootIds: [], canUndo: true, canRedo: false, syncState: 'live'}; },
 };
 return {calls, commands: todayCommands(runtime, () => ({workspaceId: 'ws-1', userId: 'u-1'}))};
}

test('todayCommands always inject verified workspaceId and forward optional cached snapshot', async () => {
 const {calls, commands} = fixture();
 await commands.todayListDates('u-2');
 await commands.todayOpenPage('u-2', '2026-11-30', 'YWJj');
 await commands.todayOpenPage('u-2', '2026-11-29', '');
 await commands.todayGetSubtree('u-2', '2026-11-30', 'node-1');
 await commands.todayCommand('u-2', '2026-11-30', {type: 'insertFirst', text: 'hello'});
 await commands.todayExtract('u-2', '2026-11-30', ['node-1'], true);
 await commands.todayAppendSession('u-1', '2026-11-30', 'sess-1', 'YWJj');
 await commands.todayClosePage('u-2', '2026-11-30');
 await commands.todayCloseAll();

 assert.deepEqual(calls.filter(([name]) => name !== 'closeAll').map(([, a]) => a.workspaceId), [
  'ws-1', 'ws-1', 'ws-1', 'ws-1', 'ws-1', 'ws-1', 'ws-1', 'ws-1',
 ]);
 assert.equal(calls[1][1].cachedSnapshotBase64, 'YWJj');
 assert.equal('cachedSnapshotBase64' in calls[2][1], false);
 assert.equal(calls[5][1].includeAncestors, true);
 assert.equal(calls[6][1].sessionId, 'sess-1');
 assert.equal(calls[6][1].cachedSnapshotBase64, 'YWJj');
});

test('todayCommands reject disconnected state and invalid dates, users, or commands before touching runtime', async () => {
 const {calls, commands} = fixture();
 for (const fn of [
  () => commands.todayListDates(''),
  () => commands.todayOpenPage('u-1', '2026-11-3'),
  () => commands.todayOpenPage('', '2026-11-30'),
  () => commands.todayGetSubtree('u-1', '2026-11-30', ''),
  () => commands.todayCommand('u-1', '2026-11-30', null),
  () => commands.todayCommand('u-1', '2026-11-30', {}),
  () => commands.todayExtract('u-1', '2026-11-30', 'not-array'),
  () => commands.todayExtract('u-1', '2026-11-30', ['']),
  () => commands.todayAppendSession('u-1', '2026-11-30', ''),
 ]) {
  assert.throws(fn, /invalid_action/);
 }
 assert.equal(calls.length, 0);

 const disconnected = todayCommands({}, () => null);
 assert.throws(() => disconnected.todayListDates('u-1'), /not_connected/);
 assert.throws(() => disconnected.todayCloseAll(), /not_connected/);
});

test('vendored Today outline document executes editing, folding, mention paste, extract, undo/redo, and snapshot round-trip', async () => {
 const bundle = await build({
  stdin: {
   contents: `
    export { LoroDoc } from 'loro-crdt';
    export * from './today-outline';
    export * from './today-types';
   `,
   resolveDir: new URL('../vendor/cloud-runtime/src/protocol/lody-shared/', import.meta.url).pathname,
   loader: 'ts',
  },
  bundle: true,
  format: 'cjs',
  platform: 'node',
  external: ['loro-crdt'],
  write: false,
 });
 const mod = {exports: {}};
 new Function('require', 'module', 'exports', bundle.outputFiles[0].text)(
  nodeRequire,
  mod,
  mod.exports,
 );
 const {
  LoroDoc,
  TODAY_MENTION_CHAR,
  openTodayOutline,
  parseTodayPasteText,
  createTodayPageUndo,
 } = mod.exports;

 const doc = new LoroDoc();
 const outline = openTodayOutline(doc);
 const undo = createTodayPageUndo(doc, {setTimer: () => () => {}});

 const firstIntent = outline.insertFirst('Review release');
 assert.ok(firstIntent && 'nodeId' in firstIntent);
 const firstId = firstIntent.nodeId;

 const splitIntent = outline.split(firstId, 'Review release'.length);
 assert.ok(splitIntent && 'nodeId' in splitIntent);
 const secondId = splitIntent.nodeId;
 outline.getText(secondId).insert(0, 'Check Android notes');
 doc.commit({origin: 'today:edit'});

 assert.equal(outline.indent([secondId]), true);
 assert.equal(outline.cycleTodo([secondId]), true);

 let snap = outline.getSnapshot();
 assert.equal(snap.visible.length, 2);
 assert.equal(snap.visible[0].hasChildren, true);
 assert.equal(snap.visible[1].depth, 1);
 assert.equal(snap.visible[1].todo, 'todo');

 // Collapse hides child; expand reveals it again (not an undo step)
 outline.setCollapsed(firstId, true);
 assert.equal(outline.getSnapshot().visible.length, 1);
 outline.setCollapsed(firstId, false);
 assert.equal(outline.getSnapshot().visible.length, 2);

 // Extract preserves hierarchy and todo state
 const fragments = outline.extract([firstId]);
 assert.equal(fragments.length, 1);
 assert.equal(fragments[0].text, 'Review release');
 assert.equal(fragments[0].children[0].todo, 'todo');

 // Subtree projection returns relative depth under focused root
 const sub = outline.getSubtree(firstId);
 assert.ok(sub);
 assert.equal(sub.visible.length, 1);
 assert.equal(sub.visible[0].id, secondId);
 assert.equal(sub.visible[0].depth, 0);

 // Outdent returns child to root
 assert.equal(outline.outdent([secondId]), true);
 assert.equal(outline.getSnapshot().visible[1].depth, 0);

 // Paste parses indented multi-line text with bullets and checkboxes into nested fragments
 const parsed = parseTodayPasteText('- [ ] Ship release\n  - Verify Android\n- Follow up');
 assert.equal(parsed.length, 2);
 assert.equal(parsed[0].text, 'Ship release');
 assert.equal(parsed[0].todo, 'todo');
 assert.equal(parsed[0].children.length, 1);
 assert.equal(parsed[0].children[0].text, 'Verify Android');
 assert.equal(parsed[1].text, 'Follow up');
 outline.paste({kind: 'after', nodeId: secondId}, parsed);
 assert.equal(outline.getSnapshot().visible.length, 5);

 // Insert mention node (Add to Today path)
 const mentionIntent = outline.insertMentionNode({parentId: null, index: 4}, {kind: 'session', id: 'sess-99'});
 assert.ok(mentionIntent && 'nodeId' in mentionIntent);
 assert.equal(
  outline.getSnapshot().visible.at(-1).mentions.some(m => m.kind === 'session' && m.id === 'sess-99'),
  true,
 );

 // Undo / redo works on edit history
 assert.equal(undo.canUndo(), true);
 undo.undo();
 assert.equal(outline.getSnapshot().visible.length, 5);
 assert.equal(undo.canRedo(), true);
 undo.redo();
 assert.equal(outline.getSnapshot().visible.length, 6);

 // Snapshot round-trip preserves exact visible structure
 const bytes = doc.export({mode: 'snapshot'});
 const restored = new LoroDoc();
 restored.import(bytes);
 const restoredOutline = openTodayOutline(restored);
 assert.deepEqual(
  restoredOutline.getSnapshot().visible.map(r => ({id: r.id, text: r.text, depth: r.depth, todo: r.todo, mentions: r.mentions})),
  outline.getSnapshot().visible.map(r => ({id: r.id, text: r.text, depth: r.depth, todo: r.todo, mentions: r.mentions})),
 );
 restoredOutline.dispose();
 outline.dispose();
 undo.dispose();
});
