// ```genui surfaces on Android run Lody's own runtime (`@lody/genui`: acorn + acorn-jsx
// parsing, the confined budgeted interpreter and host-owned state) inside one isolated
// QuickJS engine (`GenuiBridge.kt`). Model code is never executed as JavaScript: it is
// parsed into an AST and interpreted with a fresh scope and budget per call, so every
// surface can share this engine. Mirrors iOS `runtime/genui/index.ts` and web's
// `genui-surface.tsx`.
//
// Wire format (all calls take and return strings or primitives):
//   value  := null | boolean | number | string | value[]
//           | {"o": {key: value}}                     plain object
//           | {"e": tag, "p": {key: value}, "c": value[]}  catalog element
//           | {"f": [generation, index]}              callable prop (handler reference)
//           | {"n": "NaN" | "Infinity" | "-Infinity"}  non-finite number
// `undefined` encodes as null and is omitted from objects.
import {
  callValue,
  compileSurface,
  compileSurfacePartial,
  createSurface,
  diagnosticOf,
  evaluate,
  isEvaluatedElement,
  isInterpretedFunction,
  parseView,
  SurfaceState,
  surfaceScope,
  type GenuiDiagnostic,
  type Surface,
  type SurfaceProgram,
  type UiElement,
  type UiNode,
  type UiValue,
} from '@lody/genui';

/** Compiled programs kept warm; state outlives eviction until `reset`. */
const LIVE_LIMIT = 48;
/** Upper bound on encoded nodes per render, so one surface cannot flood the bridge. */
const ENCODE_LIMIT = 20_000;
const ENCODE_DEPTH = 64;
const MAX_LOCAL_COMPONENT_DEPTH = 16;
/** Bounded ring of recent handler tables per surface so rapid gesture chains (`onPointerDown` -> `onPointerUp` -> `onClick`) and `useInterval` ticks never drop in-flight clicks. */
const RECENT_HANDLER_GENERATIONS = 8;

/** Built-in catalog tags (mirrors Web `GENUI_CATALOG`); anything else may resolve to a local function component. */
const CATALOG_TAGS = new Set<string>([
  '#fragment',
  'Card',
  'Grid',
  'Box',
  'Row',
  'Column',
  'Divider',
  'Spacer',
  'Text',
  'Span',
  'List',
  'List:Item',
  'Code',
  'CodeBlock',
  'Diff',
  'Link',
  'Heading',
  'Badge',
  'Progress',
  'Alert',
  'Tabs',
  'Tabs:Panel',
  'Accordion',
  'Accordion:Item',
  'Table',
  'Table:Row',
  'Table:Cell',
  'Stat',
  'Chart',
  'BarChart',
  'Timeline',
  'Flow',
  'Flow:Node',
  'Flow:Arrow',
  'Flow:Split',
  'Icon',
  'Button',
  'Input',
  'NumberField',
  'Textarea',
  'Checkbox',
  'Switch',
  'Select',
  'SegmentedControl',
  'RadioGroup',
  'Radio',
  'Slider',
  'Mock',
  'Mock:Col',
  'Mock:Row',
  'Mock:Cell',
  'Mock:Box',
  'Mock:Lines',
  'svg',
  'defs',
  'linearGradient',
  'radialGradient',
  'stop',
  'clipPath',
  'marker',
  'g',
  'rect',
  'circle',
  'ellipse',
  'line',
  'polyline',
  'polygon',
  'path',
  'svg:text',
  'svg:tspan',
]);

interface Live {
  source: string;
  streaming: boolean;
  surface: Surface;
  minGeneration: number;
  generation: number;
  handlers: unknown[];
  recentHandlers: Map<number, unknown[]>;
  eventDiagnostics: GenuiDiagnostic[];
  scope: Record<string, unknown>;
  intervalDelays: (number | null)[];
}

type HostEffect =
  | { type: 'sendPrompt'; prompt: string }
  | { type: 'fillPrompt'; text: string }
  | { type: 'copy'; text: string }
  | { type: 'openFile'; path: string; line?: number; endLine?: number }
  | { type: 'openSession'; target: string }
  | { type: 'openToday'; target?: string; date?: string; focus?: string; userId?: string }
  | { type: 'downloadText'; filename: string; content: string }
  | { type: 'toast'; message: string; tone?: string };

interface ActiveEventCollector {
  prompts: string[];
  copies: string[];
  effects: HostEffect[];
}

const states = new Map<string, SurfaceState>();
const live = new Map<string, Live>();
let generations = 0;
/** Active user-initiated event collector; null during render, state init, and intervals. */
let activeEvent: ActiveEventCollector | null = null;

function requireEvent(name: string): ActiveEventCollector {
  if (!activeEvent) {
    throw new Error(`lody.${name} can only be called from an event handler`);
  }
  return activeEvent;
}

function positiveInt(value: unknown): number | undefined {
  if (typeof value !== 'number' || !Number.isFinite(value)) return undefined;
  const rounded = Math.floor(value);
  return rounded >= 1 ? rounded : undefined;
}

const lody = Object.freeze({
  sendPrompt(text: unknown) {
    const collector = requireEvent('sendPrompt');
    if (text === undefined || text === null) return;
    const value = String(text);
    collector.prompts.push(value);
    collector.effects.push({ type: 'sendPrompt', prompt: value });
  },
  fillPrompt(text: unknown) {
    const collector = requireEvent('fillPrompt');
    if (text === undefined || text === null) return;
    collector.effects.push({ type: 'fillPrompt', text: String(text) });
  },
  copy(text: unknown) {
    const collector = requireEvent('copy');
    if (text === undefined || text === null) return;
    const value = String(text);
    collector.copies.push(value);
    collector.effects.push({ type: 'copy', text: value });
  },
  openFile(path: unknown, options?: unknown) {
    const collector = requireEvent('openFile');
    if (typeof path !== 'string') return;
    const opts = options && typeof options === 'object' ? (options as Record<string, unknown>) : undefined;
    const line = positiveInt(opts?.line);
    const endLine = positiveInt(opts?.endLine);
    collector.effects.push({
      type: 'openFile',
      path,
      ...(line !== undefined ? { line } : {}),
      ...(endLine !== undefined ? { endLine } : {}),
    });
  },
  openSession(target: unknown) {
    const collector = requireEvent('openSession');
    if (typeof target !== 'string') return;
    collector.effects.push({ type: 'openSession', target });
  },
  openToday(target?: unknown) {
    const collector = requireEvent('openToday');
    if (typeof target === 'string') {
      collector.effects.push({ type: 'openToday', target });
      return;
    }
    if (target && typeof target === 'object') {
      const opts = target as Record<string, unknown>;
      collector.effects.push({
        type: 'openToday',
        ...(typeof opts.date === 'string' ? { date: opts.date } : {}),
        ...(typeof opts.focus === 'string' ? { focus: opts.focus } : {}),
        ...(typeof opts.userId === 'string' ? { userId: opts.userId } : {}),
      });
      return;
    }
    collector.effects.push({ type: 'openToday' });
  },
  downloadText(filename: unknown, content: unknown) {
    const collector = requireEvent('downloadText');
    if (content === undefined || content === null) return;
    collector.effects.push({
      type: 'downloadText',
      filename: typeof filename === 'string' ? filename : '',
      content: String(content),
    });
  },
  toast(message: unknown, tone?: unknown) {
    const collector = requireEvent('toast');
    if (message === undefined || message === null) return;
    collector.effects.push({
      type: 'toast',
      message: String(message),
      ...(typeof tone === 'string' ? { tone } : {}),
    });
  },
});

function stateFor(key: string): SurfaceState {
  let state = states.get(key);
  if (!state) {
    state = new SurfaceState(key);
    states.set(key, state);
  }
  return state;
}

function compile(source: string, streaming: boolean): SurfaceProgram {
  try {
    return streaming ? compileSurfacePartial(source) : compileSurface(source);
  } catch (error) {
    // `splitDirectives` throws on an unclosed directive in a settled fence.
    return {
      declarations: [],
      derived: [],
      intervals: [],
      view: { kind: 'text', parts: [] },
      diagnostics: [diagnosticOf(error, 'directives')],
    };
  }
}

function isEmpty(view: UiNode): boolean {
  if (view.kind === 'text') return (view.parts?.length ?? 0) === 0;
  return view.children.length === 0;
}

function touch(key: string, entry: Live) {
  live.delete(key);
  live.set(key, entry);
  while (live.size > LIVE_LIMIT) {
    const oldest = live.keys().next().value as string;
    live.delete(oldest);
  }
}

// Render walk (web `genui-surface.tsx`).

interface Walk {
  scope: Record<string, unknown>;
  diagnostics: GenuiDiagnostic[];
}

type Child = { text: string } | { value: unknown };

function evalUiValue(value: UiValue, walk: Walk): unknown {
  if (value.kind === 'literal') return value.value;
  try {
    return evaluate(value.node, walk.scope);
  } catch (error) {
    walk.diagnostics.push({
      phase: 'eval',
      message: error instanceof Error ? error.message : String(error),
    });
    return undefined;
  }
}

function containsEvaluatedElement(value: unknown): boolean {
  if (isEvaluatedElement(value)) return true;
  if (Array.isArray(value)) return value.some(containsEvaluatedElement);
  return false;
}

function stringifyTextPart(value: unknown): string {
  if (value === undefined || value === null || typeof value === 'boolean') return '';
  if (Array.isArray(value)) return value.map(stringifyTextPart).join('');
  return String(value);
}

function walkNode(node: UiNode, walk: Walk): Child[] {
  if (node.kind === 'text') {
    const evaluated = node.parts.map((part) =>
      typeof part === 'string' ? part : evalUiValue(part, walk),
    );
    if (!evaluated.some(containsEvaluatedElement)) {
      return [{ text: evaluated.map(stringifyTextPart).join('') }];
    }
    return evaluated.map((value) => ({ value }));
  }
  return [{ value: walkElement(node, walk) }];
}

function walkElement(node: UiElement, walk: Walk): unknown {
  const props: Record<string, unknown> = {};
  for (const prop of node.props) {
    const value = evalUiValue(prop.value, walk);
    if (prop.spread) {
      if (typeof value === 'object' && value !== null) Object.assign(props, value);
      continue;
    }
    props[prop.name] = value;
  }
  const children = node.children.flatMap((child) => walkNode(child, walk));
  return { kind: 'walked-element', tag: node.tag, props, children };
}

// Wire encoding.

class Encoder {
  count = 0;
  readonly handlers: unknown[] = [];
  constructor(
    readonly generation: number,
    readonly walk: Walk,
  ) {}

  child(child: Child, depth = 0, componentDepth = 0): unknown {
    if ('text' in child) return child.text;
    return this.dynamic(child.value, depth, componentDepth);
  }

  /** A value in child position (web `renderDynamicValue`). */
  dynamic(value: unknown, depth: number, componentDepth = 0): unknown {
    if (++this.count > ENCODE_LIMIT || depth > ENCODE_DEPTH) return null;
    if (value === undefined || value === null || typeof value === 'boolean') return null;
    if (typeof value === 'string') return value;
    if (typeof value === 'number') return String(value);
    if (Array.isArray(value))
      return value.map((item) => this.dynamic(item, depth + 1, componentDepth));
    if (isWalked(value)) {
      return this.resolveElement(
        value.tag,
        value.props,
        value.children.map((child) => ('text' in child ? child.text : child.value)),
        depth,
        componentDepth,
      );
    }
    if (isEvaluatedElement(value)) {
      return this.resolveElement(value.tag, value.props, value.children, depth, componentDepth);
    }
    return String(value);
  }

  private resolveElement(
    tag: string,
    props: Record<string, unknown>,
    rawChildren: unknown[],
    depth: number,
    componentDepth: number,
  ): unknown {
    if (!CATALOG_TAGS.has(tag)) {
      const localComponent = this.walk.scope[tag];
      if (isInterpretedFunction(localComponent)) {
        if (componentDepth >= MAX_LOCAL_COMPONENT_DEPTH) {
          this.walk.diagnostics.push({
            phase: 'eval',
            message: `component recursion depth exceeded for '${tag}'`,
          });
          return null;
        }
        const componentProps: Record<string, unknown> = {};
        for (const [name, val] of Object.entries(props)) {
          if (name === 'key') continue;
          componentProps[name] = val;
        }
        if (rawChildren.length === 1) componentProps.children = rawChildren[0];
        else if (rawChildren.length > 1) componentProps.children = rawChildren;
        try {
          const rendered = callValue(localComponent, undefined, [componentProps]);
          return this.dynamic(rendered, depth + 1, componentDepth + 1);
        } catch (error) {
          this.walk.diagnostics.push({
            phase: 'eval',
            message: error instanceof Error ? error.message : String(error),
          });
          return null;
        }
      }
    }
    return this.element(
      tag,
      props,
      rawChildren.map((child) => this.dynamic(child, depth + 1, componentDepth)),
      depth,
      componentDepth,
    );
  }

  element(
    tag: string,
    props: Record<string, unknown>,
    children: unknown[],
    depth: number,
    componentDepth = 0,
  ) {
    const encoded: Record<string, unknown> = {};
    for (const [name, value] of Object.entries(props)) {
      if (name === 'key' || value === undefined) continue;
      encoded[name] = this.prop(value, depth + 1, componentDepth);
    }
    return { e: tag, p: encoded, c: children };
  }

  /** A prop value: data keeps its JSON shape, callables become handler references. */
  prop(value: unknown, depth: number, componentDepth = 0): unknown {
    if (++this.count > ENCODE_LIMIT || depth > ENCODE_DEPTH) return null;
    if (value === undefined || value === null) return null;
    if (typeof value === 'boolean' || typeof value === 'string') return value;
    if (typeof value === 'number') {
      return Number.isFinite(value) ? value : { n: String(value) };
    }
    if (typeof value === 'function' || isInterpretedFunction(value)) {
      this.handlers.push(value);
      return { f: [this.generation, this.handlers.length - 1] };
    }
    if (Array.isArray(value))
      return value.map((item) => this.prop(item, depth + 1, componentDepth));
    if (isWalked(value)) {
      return this.resolveElement(
        value.tag,
        value.props,
        value.children.map((child) => ('text' in child ? child.text : child.value)),
        depth,
        componentDepth,
      );
    }
    if (isEvaluatedElement(value)) {
      return this.resolveElement(value.tag, value.props, value.children, depth, componentDepth);
    }
    if (typeof value === 'object') {
      const fields: Record<string, unknown> = {};
      for (const [name, field] of Object.entries(value as Record<string, unknown>)) {
        if (field !== undefined) fields[name] = this.prop(field, depth + 1, componentDepth);
      }
      return { o: fields };
    }
    return String(value);
  }
}

interface Walked {
  kind: 'walked-element';
  tag: string;
  props: Record<string, unknown>;
  children: Child[];
}

function isWalked(value: unknown): value is Walked {
  return typeof value === 'object' && value !== null && (value as Walked).kind === 'walked-element';
}

// Bridge entry points.

function renderLive(entry: Live) {
  const derivedDiagnostics: GenuiDiagnostic[] = [];
  const walk: Walk = {
    scope: surfaceScope(entry.surface, { lody }, derivedDiagnostics),
    diagnostics: derivedDiagnostics,
  };
  const children = walkNode(entry.surface.program.view, walk);
  const encoder = new Encoder(++generations, walk);
  const nodes = children.map((child) => encoder.child(child));
  const intervals: (number | null)[] = entry.streaming
    ? []
    : (entry.surface.program.intervals ?? []).map((spec) => {
        let rawDelay: unknown = null;
        try {
          rawDelay = evaluate(spec.delay, walk.scope);
        } catch {
          rawDelay = null;
        }
        return typeof rawDelay === 'number' && Number.isFinite(rawDelay) && rawDelay > 0
          ? Math.max(50, Math.min(60_000, Math.round(rawDelay)))
          : null;
      });
  if (entry.minGeneration === 0) {
    entry.minGeneration = encoder.generation;
  }
  entry.generation = encoder.generation;
  entry.handlers = encoder.handlers;
  entry.recentHandlers.set(encoder.generation, encoder.handlers);
  while (entry.recentHandlers.size > RECENT_HANDLER_GENERATIONS) {
    const oldestGen = entry.recentHandlers.keys().next().value as number;
    entry.recentHandlers.delete(oldestGen);
  }
  entry.scope = walk.scope;
  entry.intervalDelays = intervals;
  const fatal = isEmpty(entry.surface.program.view) && !entry.streaming;
  const diagnostics = [
    ...entry.surface.diagnostics,
    ...walk.diagnostics,
    ...entry.eventDiagnostics,
  ].map(({ phase, message, offset }) => ({ phase, message, offset }));
  return {
    generation: entry.generation,
    fatal,
    nodes,
    diagnostics,
    ...(intervals.length > 0 ? { intervals } : {}),
  };
}

function mount(key: string, source: string, streaming: boolean): string {
  let entry = live.get(key);
  if (!entry || entry.source !== source || entry.streaming !== streaming) {
    const program = compile(source, streaming);
    entry = {
      source,
      streaming,
      surface: createSurface(key, program, { state: stateFor(key) }),
      minGeneration: 0,
      generation: 0,
      handlers: [],
      recentHandlers: new Map(),
      eventDiagnostics: entry?.eventDiagnostics ?? [],
      scope: {},
      intervalDelays: [],
    };
  }
  touch(key, entry);
  return JSON.stringify(renderLive(entry));
}

function runHandler(
  key: string,
  generation: number,
  index: number,
  args: string,
): {
  entry: Live | undefined;
  prompts: string[];
  copies: string[];
  effects: HostEffect[];
  changed: boolean;
  errored: boolean;
} {
  const entry = live.get(key);
  const table = entry?.recentHandlers.get(generation);
  // Reject unknown surfaces, evicted/recompiled generations, and out-of-range handler indices.
  if (!entry || !table || index < 0 || index >= table.length) {
    return { entry: undefined, prompts: [], copies: [], effects: [], changed: false, errored: false };
  }
  const handler = table[index];
  const version = entry.surface.state.version;
  const values = parseArguments(args);
  let errored = false;
  const previousEvent = activeEvent;
  const collector: ActiveEventCollector = { prompts: [], copies: [], effects: [] };
  activeEvent = collector;
  try {
    if (isInterpretedFunction(handler)) {
      callValue(handler, undefined, values);
    } else if (typeof handler === 'function') {
      handler(...values);
    }
  } catch (error) {
    errored = true;
    entry.eventDiagnostics.push({
      phase: 'eval',
      message: error instanceof Error ? error.message : String(error),
    });
  } finally {
    activeEvent = previousEvent;
  }
  return {
    entry,
    prompts: collector.prompts,
    copies: collector.copies,
    effects: collector.effects,
    changed: entry.surface.state.version !== version,
    errored,
  };
}

function invoke(key: string, generation: number, index: number, args: string): string {
  const result = runHandler(key, generation, index, args);
  const payload: Record<string, unknown> = {
    prompts: result.prompts,
    changed: result.changed,
  };
  if (result.copies.length > 0) payload.copies = result.copies;
  if (result.effects.length > 0) payload.effects = result.effects;
  return JSON.stringify(payload);
}

/** Runs a handler and immediately re-renders in one bridge call when state or diagnostics changed. */
function invokeAndMount(key: string, generation: number, index: number, args: string): string {
  const result = runHandler(key, generation, index, args);
  const payload: Record<string, unknown> = {
    prompts: result.prompts,
    changed: result.changed,
    tree: null,
  };
  if (result.copies.length > 0) payload.copies = result.copies;
  if (result.effects.length > 0) payload.effects = result.effects;
  if (!result.entry || (!result.changed && !result.errored)) {
    return JSON.stringify(payload);
  }
  touch(key, result.entry);
  payload.tree = renderLive(result.entry);
  return JSON.stringify(payload);
}

/** Runs one `useInterval` callback outside event context (`lody.*` remains blocked). */
function tickInterval(key: string, generation: number, index: number): string {
  const entry = live.get(key);
  const intervals = entry?.surface.program.intervals ?? [];
  if (
    !entry ||
    entry.streaming ||
    generation < entry.minGeneration ||
    generation > entry.generation ||
    index < 0 ||
    index >= intervals.length ||
    entry.intervalDelays[index] === null
  ) {
    return JSON.stringify({ changed: false, tree: null });
  }
  const spec = intervals[index];
  const version = entry.surface.state.version;
  let errored = false;
  try {
    const cb = evaluate(spec.callback, entry.scope);
    if (isInterpretedFunction(cb)) {
      callValue(cb, undefined, []);
    }
  } catch (error) {
    errored = true;
    entry.eventDiagnostics.push({
      phase: 'eval',
      message: error instanceof Error ? error.message : String(error),
    });
  }
  const changed = entry.surface.state.version !== version;
  if (!changed && !errored) {
    return JSON.stringify({ changed: false, tree: null });
  }
  touch(key, entry);
  return JSON.stringify({ changed, tree: renderLive(entry) });
}

function parseArguments(args: string): unknown[] {
  try {
    const parsed: unknown = JSON.parse(args);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

/** Whether a settled fence mounts at all; otherwise the host keeps its code block. */
function renderable(source: string): boolean {
  return !isEmpty(compile(source, false).view);
}

// Inline catalog tags in ordinary Markdown (web `remark-genui-inline.ts` `tryParse`):
// one element, literal props only, no element children.
function inlineElement(source: string): UiElement | undefined {
  let node: UiNode;
  try {
    node = parseView(source);
  } catch {
    return undefined;
  }
  if (node.kind !== 'element' || node.tag !== '#fragment') return undefined;
  const elements = node.children.filter((child) => child.kind === 'element');
  if (elements.length !== 1) return undefined;
  const only = elements[0];
  if (only.kind !== 'element' || only.children.some((child) => child.kind === 'element')) {
    return undefined;
  }
  return only;
}

function extractStaticLiteral(value: UiValue): { ok: true; value: unknown } | { ok: false } {
  if (value.kind === 'literal') return { ok: true, value: value.value };
  const ast = value.node as {
    type?: string;
    value?: unknown;
    operator?: string;
    argument?: { type?: string; value?: unknown };
  };
  if (
    ast.type === 'Literal' &&
    (typeof ast.value === 'string' ||
      typeof ast.value === 'number' ||
      typeof ast.value === 'boolean' ||
      ast.value === null)
  ) {
    return { ok: true, value: ast.value };
  }
  if (
    ast.type === 'UnaryExpression' &&
    ast.operator === '-' &&
    ast.argument?.type === 'Literal' &&
    typeof ast.argument.value === 'number'
  ) {
    return { ok: true, value: -ast.argument.value };
  }
  return { ok: false };
}

function inlineTag(source: string): string | null {
  let selfClosing = true;
  let element = inlineElement(source);
  if (!element && !source.includes('/>')) {
    selfClosing = false;
    element = inlineElement(source.replace(/>\s*$/, '/>'));
  }
  if (!element) return null;
  const props: Record<string, unknown> = {};
  for (const prop of element.props) {
    if (prop.spread) return null;
    const extracted = extractStaticLiteral(prop.value);
    if (!extracted.ok) return null;
    const value = extracted.value;
    if (typeof value === 'number' && !Number.isFinite(value)) return null;
    props[prop.name] = value;
  }
  return JSON.stringify({ tag: element.tag, props, selfClosing });
}

function reset() {
  states.clear();
  live.clear();
}

// `@lody/genui` hands programs the real `Math`, `JSON`, `Array`, ... together with
// `Object.assign`, so `Object.assign(JSON, { stringify })` would otherwise rewrite a
// built-in every surface in this shared engine (and this bridge) depends on. Freeze
// everything a program can reach once the bundle has initialised.
function lockdown() {
  const seen = new Set<unknown>();
  const freeze = (value: unknown) => {
    if ((typeof value !== 'object' && typeof value !== 'function') || value === null) return;
    if (seen.has(value)) return;
    seen.add(value);
    Object.freeze(value);
    for (const key of Reflect.ownKeys(value)) {
      const descriptor = Object.getOwnPropertyDescriptor(value, key);
      if (!descriptor) continue;
      freeze(descriptor.value);
      freeze(descriptor.get);
      freeze(descriptor.set);
    }
  };
  const roots: unknown[] = [
    Math,
    JSON,
    Object,
    Array,
    String,
    Number,
    Boolean,
    Date,
    RegExp,
    Map,
    Set,
    isNaN,
    isFinite,
    parseFloat,
    parseInt,
    encodeURIComponent,
    decodeURIComponent,
    Object.prototype,
    Array.prototype,
    String.prototype,
    Number.prototype,
    Boolean.prototype,
    Date.prototype,
    RegExp.prototype,
    Map.prototype,
    Set.prototype,
    Function.prototype,
  ];
  if (typeof globalThis.URLSearchParams === 'function') {
    roots.push(globalThis.URLSearchParams, globalThis.URLSearchParams.prototype);
  }
  if (typeof globalThis.Intl === 'object' && globalThis.Intl !== null) {
    roots.push(globalThis.Intl);
  }
  for (const root of roots) {
    try {
      freeze(root);
    } catch {
      // Some host runtimes expose non-freezable exotic globals.
    }
  }
}

lockdown();

(globalThis as { lodyGenui?: unknown }).lodyGenui = Object.freeze({
  mount,
  invoke,
  invokeAndMount,
  tickInterval,
  renderable,
  inlineTag,
  reset,
});
