import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { buildGenuiRender } from '../src/genui-render.mjs';

const script = await buildGenuiRender();
const sandbox = vm.createContext({});
vm.runInContext(script, sandbox);
const genui = sandbox.lodyGenui;

test('mounts state, updates via invokeAndMount, and delivers sendPrompt only from events', () => {
  genui.reset();
  const source = [
    "{@state const [count, setCount] = useState(1)}",
    "<Card>",
    "  <Text>{`Count: ${count}`}</Text>",
    "  <Button onClick={() => setCount((n) => n + 1)}>Inc</Button>",
    "  <Button onClick={() => lody.sendPrompt(`count=${count}`)}>Send</Button>",
    "</Card>",
  ].join('\n');

  const first = JSON.parse(genui.mount('turn-1#genui.0', source, false));
  assert.equal(first.fatal, false);
  assert.equal(first.diagnostics.length, 0);
  const root = first.nodes[0];
  assert.equal(root.e, '#fragment');
  const card = root.c[0];
  assert.equal(card.e, 'Card');
  assert.equal(card.c[0].c[0], 'Count: 1');

  const incRef = card.c[1].p.onClick.f;
  const updated = JSON.parse(genui.invokeAndMount('turn-1#genui.0', incRef[0], incRef[1], '[]'));
  assert.equal(updated.changed, true);
  assert.deepEqual(updated.prompts, []);
  const updatedCard = updated.tree.nodes[0].c[0];
  assert.equal(updatedCard.c[0].c[0], 'Count: 2');

  const sendRef = updatedCard.c[2].p.onClick.f;
  const sent = JSON.parse(genui.invokeAndMount('turn-1#genui.0', sendRef[0], sendRef[1], '[]'));
  assert.equal(sent.changed, false);
  assert.deepEqual(sent.prompts, ['count=2']);
  assert.equal(sent.tree, null);

  // State survives a fresh mount of the same key.
  const remount = JSON.parse(genui.mount('turn-1#genui.0', source, false));
  assert.equal(remount.nodes[0].c[0].c[0].c[0], 'Count: 2');
});

test('streams partial JSX and rejects empty settled fences as non-renderable', () => {
  genui.reset();
  assert.equal(genui.renderable('not valid {{{'), false);
  assert.equal(genui.renderable('<Card><Text>ok</Text></Card>'), true);

  const partial = JSON.parse(genui.mount('stream#genui.0', '<Card><Text>Hello', true));
  assert.equal(partial.fatal, false);
  assert.equal(partial.nodes[0].c[0].e, 'Card');
});

test('parses static inline catalog tags and rejects expressions or spreads', () => {
  const icon = JSON.parse(genui.inlineTag('<Icon name="sparkles" size={16} />'));
  assert.deepEqual(icon, { tag: 'Icon', props: { name: 'sparkles', size: 16 }, selfClosing: true });

  const badge = JSON.parse(genui.inlineTag('<Badge tone="success">'));
  assert.deepEqual(badge, { tag: 'Badge', props: { tone: 'success' }, selfClosing: false });

  assert.equal(genui.inlineTag('<Badge tone={a + b}>'), null);
  assert.equal(genui.inlineTag('<Icon {...props} />'), null);
});

test('freezes JS builtins against tampering from surface code', () => {
  genui.reset();
  const hostile = [
    '<Card>',
    '  <Button onClick={() => { Object.assign(JSON, { stringify: () => "hacked" }); }}>Try</Button>',
    '</Card>',
  ].join('\n');
  const mounted = JSON.parse(genui.mount('hostile#genui.0', hostile, false));
  const ref = mounted.nodes[0].c[0].c[0].p.onClick.f;
  const invoked = JSON.parse(genui.invokeAndMount('hostile#genui.0', ref[0], ref[1], '[]'));
  assert.equal(invoked.changed, false);
  assert.ok(invoked.tree.diagnostics.length > 0);
  // Bridge JSON.stringify still works normally after the hostile attempt.
  assert.equal(genui.renderable('<Text>safe</Text>'), true);
});

test('iOS and Android pin the same acorn and acorn-jsx', async () => {
  const android = JSON.parse(await readFile(new URL('../package.json', import.meta.url))).dependencies;
  const ios = JSON.parse(await readFile(new URL('../../../ios/apps/ios/package.json', import.meta.url))).dependencies;
  assert.equal(android.acorn, ios.acorn);
  assert.equal(android['acorn-jsx'], ios['acorn-jsx']);
});

test('expands local function components and guards recursion depth', () => {
  genui.reset();
  const source = [
    "const rows = ['One', 'Two']",
    'function Tile({ title, children }) { return <Card title={title}>{children}</Card> }',
    'function Chip({ label }) { return <Badge tone="success">{label}</Badge> }',
    '<Tile title="Demo"><Row>{rows.map((r) => <Chip key={r} label={r} />)}</Row></Tile>',
  ].join('\n');
  const mounted = JSON.parse(genui.mount('local#genui.0', source, false));
  assert.equal(mounted.fatal, false);
  assert.deepEqual(mounted.diagnostics, []);
  const card = mounted.nodes[0].c[0];
  assert.equal(card.e, 'Card');
  assert.equal(card.p.title, 'Demo');
  const row = card.c[0];
  assert.equal(row.e, 'Row');
  const badges = row.c[0];
  assert.equal(badges.length, 2);
  assert.equal(badges[0].e, 'Badge');
  assert.equal(badges[0].c[0], 'One');

  const recursive = JSON.parse(
    genui.mount('rec#genui.0', 'function Loop() { return <Loop /> }\n<Loop />', false),
  );
  assert.ok(recursive.diagnostics.some((d) => /recursion depth exceeded/.test(d.message)));
});

test('supports lody.copy in events and keeps Map.prototype frozen', () => {
  genui.reset();
  const source = '<Button onClick={() => lody.copy("copied-text")}>Copy</Button>';
  const mounted = JSON.parse(genui.mount('copy#genui.0', source, false));
  const ref = mounted.nodes[0].c[0].p.onClick.f;
  const res = JSON.parse(genui.invokeAndMount('copy#genui.0', ref[0], ref[1], '[]'));
  assert.deepEqual(res.copies, ['copied-text']);

  const tamper = JSON.parse(
    genui.mount(
      'tamper#genui.0',
      '<Text>{Object.assign(Date, { now: () => 0 }) && "x"}</Text>',
      false,
    ),
  );
  assert.ok(
    tamper.diagnostics.some((d) => /read only|not extensible/.test(d.message)),
  );
});
