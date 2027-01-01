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

test('collects expanded lody.* host effects only in events and diagnoses passive render calls', () => {
  genui.reset();
  const passive = JSON.parse(
    genui.mount(
      'passive#genui.0',
      '<Text>{lody.toast("hi") || "ok"}</Text>',
      false,
    ),
  );
  assert.ok(
    passive.diagnostics.some((d) => /lody\.toast can only be called from an event handler/.test(d.message)),
  );

  const source = [
    '<Button onClick={() => {',
    '  lody.fillPrompt("draft text");',
    '  lody.openFile("src/main.kt", { line: 12, endLine: 20 });',
    '  lody.openSession("sess-42");',
    '  lody.openToday({ date: "2026-12-29", focus: "1@2" });',
    '  lody.downloadText("report.csv", "a,b\\n1,2");',
    '  lody.toast("Saved", "success");',
    '}}>Run</Button>',
  ].join('\n');
  const mounted = JSON.parse(genui.mount('caps#genui.0', source, false));
  const ref = mounted.nodes[0].c[0].p.onClick.f;
  const res = JSON.parse(genui.invokeAndMount('caps#genui.0', ref[0], ref[1], '[]'));
  assert.deepEqual(res.effects, [
    { type: 'fillPrompt', text: 'draft text' },
    { type: 'openFile', path: 'src/main.kt', line: 12, endLine: 20 },
    { type: 'openSession', target: 'sess-42' },
    { type: 'openToday', date: '2026-12-29', focus: '1@2' },
    { type: 'downloadText', filename: 'report.csv', content: 'a,b\n1,2' },
    { type: 'toast', message: 'Saved', tone: 'success' },
  ]);
});

test('runs useInterval timers via tickInterval, clamps delays, and blocks lody.* inside intervals', () => {
  genui.reset();
  const source = [
    'const [ticks, setTicks] = useState(0)',
    'const [running, setRunning] = useState(true)',
    'useInterval(() => setTicks((t) => t + 1), running ? 20 : null)',
    'useInterval(() => lody.toast("blocked"), 500)',
    '<Column>',
    '  <Text>{`Ticks: ${ticks}`}</Text>',
    '  <Button onClick={() => setRunning(false)}>Pause</Button>',
    '</Column>',
  ].join('\n');

  const mounted = JSON.parse(genui.mount('timer#genui.0', source, false));
  assert.deepEqual(mounted.intervals, [50, 500]);

  const tick0 = JSON.parse(genui.tickInterval('timer#genui.0', mounted.generation, 0));
  assert.equal(tick0.changed, true);
  assert.equal(tick0.tree.nodes[0].c[0].c[0].c[0], 'Ticks: 1');

  // Interval callbacks must never invoke lody.* host capabilities.
  const tick1 = JSON.parse(genui.tickInterval('timer#genui.0', tick0.tree.generation, 1));
  assert.equal(tick1.changed, false);
  assert.ok(
    tick1.tree.diagnostics.some((d) => /lody\.toast can only be called from an event handler/.test(d.message)),
  );

  // Pausing flips the interval delay to null and disables further ticks.
  const pauseRef = tick1.tree.nodes[0].c[0].c[1].p.onClick.f;
  const paused = JSON.parse(genui.invokeAndMount('timer#genui.0', pauseRef[0], pauseRef[1], '[]'));
  assert.deepEqual(paused.tree.intervals, [null, 500]);
  const skipped = JSON.parse(genui.tickInterval('timer#genui.0', paused.tree.generation, 0));
  assert.equal(skipped.changed, false);
  assert.equal(skipped.tree, null);
});

test('concurrent useInterval ticks from the same generation both run, while recompiled surfaces reject stale ticks', () => {
  genui.reset();
  const source = [
    'const [a, setA] = useState(0)',
    'const [b, setB] = useState(0)',
    'useInterval(() => setA((x) => x + 1), 100)',
    'useInterval(() => setB((x) => x + 1), 100)',
    '<Text>{`${a}/${b}`}</Text>',
  ].join('\n');

  const mounted = JSON.parse(genui.mount('dual#genui.0', source, false));
  const sharedGen = mounted.generation;

  const tick0 = JSON.parse(genui.tickInterval('dual#genui.0', sharedGen, 0));
  assert.equal(tick0.changed, true);
  assert.equal(tick0.tree.nodes[0].c[0].c[0], '1/0');

  // Second interval fired in the same frame with the same generation must not be dropped.
  const tick1 = JSON.parse(genui.tickInterval('dual#genui.0', sharedGen, 1));
  assert.equal(tick1.changed, true);
  assert.equal(tick1.tree.nodes[0].c[0].c[0], '1/1');

  // Recompiling the surface with a new program bumps minGeneration and rejects stale ticks.
  const replacement = [
    'const [a, setA] = useState(10)',
    'useInterval(() => setA((x) => x + 1), 100)',
    '<Text>{`v2:${a}`}</Text>',
  ].join('\n');
  const remounted = JSON.parse(genui.mount('dual#genui.0', replacement, false));
  assert.ok(remounted.generation > tick1.tree.generation);
  const stale = JSON.parse(genui.tickInterval('dual#genui.0', tick1.tree.generation, 0));
  assert.equal(stale.changed, false);
  assert.equal(stale.tree, null);

  // Fresh tick on the new program still works.
  const fresh = JSON.parse(genui.tickInterval('dual#genui.0', remounted.generation, 0));
  assert.equal(fresh.changed, true);
  assert.equal(fresh.tree.nodes[0].c[0].c[0], 'v2:2');
});

test('retains recent handler generations across rapid pointer-down, pointer-up, and click chains', () => {
  genui.reset();
  const source = [
    'const [state, setState] = useState("idle")',
    'const [hits, setHits] = useState(0)',
    '<svg viewBox="0 0 100 100" onPointerDown={() => setState("down")} onPointerUp={() => setState("up")}>',
    '  <circle cx="50" cy="50" r="20" onClick={() => setHits((h) => h + 1)} />',
    '</svg>',
    '<Text>{`${state}:${hits}`}</Text>',
  ].join('\n');

  const mounted = JSON.parse(genui.mount('svg-chain#genui.0', source, false));
  const svg = mounted.nodes[0].c.find((n) => n && typeof n === 'object' && n.e === 'svg');
  const circle = svg.c.find((n) => n && typeof n === 'object' && n.e === 'circle');
  const downRef = svg.p.onPointerDown.f;
  const upRef = svg.p.onPointerUp.f;
  const clickRef = circle.p.onClick.f;

  const readText = (tree) => tree.nodes[0].c.find((n) => n && typeof n === 'object' && n.e === 'Text').c[0];

  // All three handlers captured from the same render generation execute sequentially without dropping.
  const afterDown = JSON.parse(genui.invokeAndMount('svg-chain#genui.0', downRef[0], downRef[1], '[]'));
  assert.equal(readText(afterDown.tree), 'down:0');
  const afterUp = JSON.parse(genui.invokeAndMount('svg-chain#genui.0', upRef[0], upRef[1], '[]'));
  assert.equal(readText(afterUp.tree), 'up:0');
  const afterClick = JSON.parse(genui.invokeAndMount('svg-chain#genui.0', clickRef[0], clickRef[1], '[]'));
  assert.equal(readText(afterClick.tree), 'up:1');
});

test('emits openSession effects for bare IDs, workspace links, and non-string failures without silent drop', () => {
  genui.reset();
  const source = [
    '<Column>',
    '  <Button onClick={() => lody.openSession("sess-42")}>Bare</Button>',
    '  <Button onClick={() => lody.openSession("lody://session/sess-99?workspace=ws-2")}>Full</Button>',
    '  <Button onClick={() => lody.openSession(null)}>Invalid</Button>',
    '</Column>',
  ].join('\n');
  const mounted = JSON.parse(genui.mount('open-session#genui.0', source, false));
  const buttons = mounted.nodes[0].c[0].c.filter((n) => n && typeof n === 'object' && n.e === 'Button');
  const bare = JSON.parse(genui.invoke('open-session#genui.0', buttons[0].p.onClick.f[0], buttons[0].p.onClick.f[1], '[]'));
  const full = JSON.parse(genui.invoke('open-session#genui.0', buttons[1].p.onClick.f[0], buttons[1].p.onClick.f[1], '[]'));
  const invalid = JSON.parse(genui.invoke('open-session#genui.0', buttons[2].p.onClick.f[0], buttons[2].p.onClick.f[1], '[]'));

  assert.deepEqual(bare.effects, [{ type: 'openSession', target: 'sess-42' }]);
  assert.deepEqual(full.effects, [{ type: 'openSession', target: 'lody://session/sess-99?workspace=ws-2' }]);
  assert.deepEqual(invalid.effects, [{ type: 'openSession', target: '' }]);
});
