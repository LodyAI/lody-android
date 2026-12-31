package app.lody.android.diagnostics

/**
 * Self-contained Markdown & GenUI fixtures exercised by [GenuiProbeActivity] on physical devices
 * across folded compact, unfolded wide, split-pane, light, and dark configurations.
 */
internal object GenuiProbeFixtures {
    val sculptureMarkdown: String = """
Status: <Badge tone="success">Ready</Badge> <Icon name="sparkles" size={16} color="accent" /> Build progress <Progress value={72} tone="accent" /> · Deploy <Progress value={100} tone="success" /> · Sync <Progress indeterminate />

```genui
{@state const [mode, setMode] = useState('torus')}
{@state const [p, setP] = useState(3)}
{@state const [q, setQ] = useState(5)}
{@state const [yaw, setYaw] = useState(35)}
{@state const [pitch, setPitch] = useState(28)}
{@state const [phase, setPhase] = useState(48)}
{@state const [twist, setTwist] = useState(24)}
{@state const [accent, setAccent] = useState('#06b6d4')}
{@state const [showShadow, setShowShadow] = useState(true)}
{@state const [showWeb, setShowWeb] = useState(true)}
{@state const [showAxes, setShowAxes] = useState(true)}
{@state const [pts, setPts] = useState([0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32,33,34,35,36,37,38,39,40,41,42,43,44,45,46,47,48,49,50,51,52,53,54,55,56,57,58,59,60,61,62,63,64,65,66,67,68,69,70,71,72,73,74,75,76,77,78,79,80,81,82,83,84,85,86,87,88,89,90,91,92,93,94,95,96])}
{@state const [webIdx, setWebIdx] = useState([0,4,8,12,16,20,24,28,32,36,40,44,48,52,56,60,64,68,72,76,80,84,88,92])}
{@state const [gridSteps, setGridSteps] = useState([-80,-40,0,40,80])}

<Card>
  <Column gap={10}>
    <Row gap={8}>
      <Icon name="sparkles" size={16} />
      <Heading level={3}>3D 谐波几何雕塑工坊</Heading>
      <Spacer />
      <Badge tone="running">{mode === 'torus' ? 'Torus Knot 3D' : mode === 'lissajous' ? 'Lissajous 3D' : mode === 'maurer' ? 'Maurer Rose 3D' : 'Spirograph 3D'}</Badge>
    </Row>

    <svg viewBox="0 0 420 270" role="img" aria-label="3D Harmonic Sculpture Viewport">
      <rect x="2" y="2" width="416" height="266" rx="10" fill="currentColor" fill-opacity="0.03" stroke="currentColor" stroke-opacity="0.14" stroke-width="1" />
      <path d="M 14 22 L 14 14 L 22 14 M 398 14 L 406 14 L 406 22 M 14 248 L 14 256 L 22 256 M 398 256 L 406 256 L 406 248" fill="none" stroke={accent} stroke-opacity="0.45" stroke-width="1.2" stroke-linecap="round" />
      <path
        d={showAxes ? (() => {
          const cy = Math.cos(yaw * 0.0174533);
          const sy = Math.sin(yaw * 0.0174533);
          const cp = Math.cos(pitch * 0.0174533);
          const sp = Math.sin(pitch * 0.0174533);
          const proj = (x, y, z) => {
            const x1 = x * cy + z * sy;
            const z1 = -x * sy + z * cy;
            const y2 = y * cp - z1 * sp;
            const z2 = y * sp + z1 * cp;
            const sc = 340 / (340 - z2);
            return `${'$'}{Math.round((210 + x1 * sc) * 10) / 10} ${'$'}{Math.round((130 - y2 * sc) * 10) / 10}`;
          };
          const a = gridSteps.map((v) => `M ${'$'}{proj(-80, -68, v)} L ${'$'}{proj(80, -68, v)}`).join(' ');
          const b = gridSteps.map((v) => `M ${'$'}{proj(v, -68, -80)} L ${'$'}{proj(v, -68, 80)}`).join(' ');
          return `${'$'}{a} ${'$'}{b}`;
        })() : ''}
        fill="none"
        stroke="currentColor"
        stroke-opacity={showAxes ? 0.1 : 0}
        stroke-width="0.8"
      />
      <polyline
        points={showShadow ? (() => {
          const cy = Math.cos(yaw * 0.0174533);
          const sy = Math.sin(yaw * 0.0174533);
          const cp = Math.cos(pitch * 0.0174533);
          const sp = Math.sin(pitch * 0.0174533);
          const ph = phase * 0.0174533;
          return pts.map((i) => {
            const t = (i / 96) * 6.2831853;
            let x = 0; let z = 0;
            if (mode === 'torus') {
              const a = 14 + twist * 0.65;
              const r = 60 + a * Math.cos(q * t + ph);
              x = r * Math.cos(p * t); z = r * Math.sin(p * t);
            } else if (mode === 'lissajous') {
              x = 82 * Math.sin(p * t + ph); z = 82 * Math.cos((p + 1) * t + twist * 0.08);
            } else if (mode === 'maurer') {
              const th = i * (19 + q * 12 + twist) * 0.0174533;
              const rad = 84 * Math.sin(p * th + ph * 0.5);
              x = rad * Math.cos(th); z = rad * Math.sin(th);
            } else {
              const amp = 18 + twist * 0.7;
              x = 45 * Math.cos(t) + amp * Math.cos(q * t + ph);
              z = 45 * Math.sin(t) - amp * Math.sin(q * t + ph);
            }
            const x1 = x * cy + z * sy;
            const z1 = -x * sy + z * cy;
            const y2 = -68 * cp - z1 * sp;
            const z2 = -68 * sp + z1 * cp;
            const sc = 340 / (340 - z2);
            return `${'$'}{Math.round((210 + x1 * sc) * 10) / 10},${'$'}{Math.round((130 - y2 * sc) * 10) / 10}`;
          }).join(' ');
        })() : ''}
        fill="none" stroke="currentColor" stroke-width="1.8" stroke-opacity={showShadow ? 0.13 : 0} stroke-linejoin="round" stroke-linecap="round"
      />
      <path
        d={showWeb ? (() => {
          const cy = Math.cos(yaw * 0.0174533);
          const sy = Math.sin(yaw * 0.0174533);
          const cp = Math.cos(pitch * 0.0174533);
          const sp = Math.sin(pitch * 0.0174533);
          const ph = phase * 0.0174533;
          const pt = (i) => {
            const t = (i / 96) * 6.2831853;
            let x = 0; let y = 0; let z = 0;
            if (mode === 'torus') {
              const a = 14 + twist * 0.65;
              const r = 60 + a * Math.cos(q * t + ph);
              x = r * Math.cos(p * t); y = a * Math.sin(q * t + ph); z = r * Math.sin(p * t);
            } else if (mode === 'lissajous') {
              x = 82 * Math.sin(p * t + ph); y = 52 * Math.sin(q * t); z = 82 * Math.cos((p + 1) * t + twist * 0.08);
            } else if (mode === 'maurer') {
              const th = i * (19 + q * 12 + twist) * 0.0174533;
              const rad = 84 * Math.sin(p * th + ph * 0.5);
              x = rad * Math.cos(th); z = rad * Math.sin(th); y = 24 * Math.cos(p * th * 2 + ph);
            } else {
              const amp = 18 + twist * 0.7;
              x = 45 * Math.cos(t) + amp * Math.cos(q * t + ph);
              z = 45 * Math.sin(t) - amp * Math.sin(q * t + ph);
              y = 30 * Math.sin(p * t + ph);
            }
            const x1 = x * cy + z * sy;
            const z1 = -x * sy + z * cy;
            const y2 = y * cp - z1 * sp;
            const z2 = y * sp + z1 * cp;
            const sc = 340 / (340 - z2);
            return `${'$'}{Math.round((210 + x1 * sc) * 10) / 10} ${'$'}{Math.round((130 - y2 * sc) * 10) / 10}`;
          };
          return webIdx.map((i) => `M ${'$'}{pt(i)} L ${'$'}{pt((i + 32) % 96)}`).join(' ');
        })() : ''}
        fill="none" stroke={accent} stroke-width="0.75" stroke-opacity={showWeb ? 0.24 : 0}
      />
      <polyline
        points={(() => {
          const cy = Math.cos(yaw * 0.0174533);
          const sy = Math.sin(yaw * 0.0174533);
          const cp = Math.cos(pitch * 0.0174533);
          const sp = Math.sin(pitch * 0.0174533);
          const ph = phase * 0.0174533;
          return pts.map((i) => {
            const t = (i / 96) * 6.2831853;
            let x = 0; let y = 0; let z = 0;
            if (mode === 'torus') {
              const a = 14 + twist * 0.65;
              const r = 60 + a * Math.cos(q * t + ph);
              x = r * Math.cos(p * t); y = a * Math.sin(q * t + ph); z = r * Math.sin(p * t);
            } else if (mode === 'lissajous') {
              x = 82 * Math.sin(p * t + ph); y = 52 * Math.sin(q * t); z = 82 * Math.cos((p + 1) * t + twist * 0.08);
            } else if (mode === 'maurer') {
              const th = i * (19 + q * 12 + twist) * 0.0174533;
              const rad = 84 * Math.sin(p * th + ph * 0.5);
              x = rad * Math.cos(th); z = rad * Math.sin(th); y = 24 * Math.cos(p * th * 2 + ph);
            } else {
              const amp = 18 + twist * 0.7;
              x = 45 * Math.cos(t) + amp * Math.cos(q * t + ph);
              z = 45 * Math.sin(t) - amp * Math.sin(q * t + ph);
              y = 30 * Math.sin(p * t + ph);
            }
            const x1 = x * cy + z * sy;
            const z1 = -x * sy + z * cy;
            const y2 = y * cp - z1 * sp;
            const z2 = y * sp + z1 * cp;
            const sc = 340 / (340 - z2);
            return `${'$'}{Math.round((210 + x1 * sc) * 10) / 10},${'$'}{Math.round((130 - y2 * sc) * 10) / 10}`;
          }).join(' ');
        })()}
        fill="none" stroke={accent} stroke-width="6.5" stroke-opacity="0.16" stroke-linejoin="round" stroke-linecap="round"
      />
      <polyline
        points={(() => {
          const cy = Math.cos(yaw * 0.0174533);
          const sy = Math.sin(yaw * 0.0174533);
          const cp = Math.cos(pitch * 0.0174533);
          const sp = Math.sin(pitch * 0.0174533);
          const ph = phase * 0.0174533;
          return pts.map((i) => {
            const t = (i / 96) * 6.2831853;
            let x = 0; let y = 0; let z = 0;
            if (mode === 'torus') {
              const a = 14 + twist * 0.65;
              const r = 60 + a * Math.cos(q * t + ph);
              x = r * Math.cos(p * t); y = a * Math.sin(q * t + ph); z = r * Math.sin(p * t);
            } else if (mode === 'lissajous') {
              x = 82 * Math.sin(p * t + ph); y = 52 * Math.sin(q * t); z = 82 * Math.cos((p + 1) * t + twist * 0.08);
            } else if (mode === 'maurer') {
              const th = i * (19 + q * 12 + twist) * 0.0174533;
              const rad = 84 * Math.sin(p * th + ph * 0.5);
              x = rad * Math.cos(th); z = rad * Math.sin(th); y = 24 * Math.cos(p * th * 2 + ph);
            } else {
              const amp = 18 + twist * 0.7;
              x = 45 * Math.cos(t) + amp * Math.cos(q * t + ph);
              z = 45 * Math.sin(t) - amp * Math.sin(q * t + ph);
              y = 30 * Math.sin(p * t + ph);
            }
            const x1 = x * cy + z * sy;
            const z1 = -x * sy + z * cy;
            const y2 = y * cp - z1 * sp;
            const z2 = y * sp + z1 * cp;
            const sc = 340 / (340 - z2);
            return `${'$'}{Math.round((210 + x1 * sc) * 10) / 10},${'$'}{Math.round((130 - y2 * sc) * 10) / 10}`;
          }).join(' ');
        })()}
        fill="none" stroke={accent} stroke-width="1.6" stroke-opacity="0.95" stroke-linejoin="round" stroke-linecap="round"
      />
      <svg:text x="20" y="25" font-size="8.5" font-weight="600" font-family="monospace" fill={accent} letter-spacing="0.6">{`HARMONIC P:${'$'}{p} Q:${'$'}{q} TWIST:${'$'}{twist}`}</svg:text>
      <svg:text x="400" y="25" font-size="8.5" font-family="monospace" text-anchor="end" opacity="0.58">{`CAM YAW ${'$'}{yaw}° · PITCH ${'$'}{pitch}°`}</svg:text>
      <svg:text x="400" y="254" font-size="8" font-family="monospace" text-anchor="end" opacity="0.52">{`PHASE ${'$'}{phase}° · 96 SEGMENTS`}</svg:text>
    </svg>

    <Row gap={6}>
      <Button size="small" variant={mode === 'torus' && p === 2 && q === 3 ? 'primary' : 'secondary'} onClick={() => { setMode('torus'); setP(2); setQ(3); setAccent('#06b6d4'); }}>三叶纽结</Button>
      <Button size="small" variant={mode === 'maurer' && p === 6 && q === 4 ? 'primary' : 'secondary'} onClick={() => { setMode('maurer'); setP(6); setQ(4); setAccent('#ec4899'); }}>星云玫瑰</Button>
      <Button size="small" variant={mode === 'lissajous' && p === 3 && q === 4 ? 'primary' : 'secondary'} onClick={() => { setMode('lissajous'); setP(3); setQ(4); setAccent('#f59e0b'); }}>利萨如弦</Button>
      <Button size="small" variant={mode === 'spiro' && p === 5 && q === 8 ? 'primary' : 'secondary'} onClick={() => { setMode('spiro'); setP(5); setQ(8); setAccent('#10b981'); }}>万花王冠</Button>
      <Spacer />
      <Button size="small" variant="ghost" onClick={() => { setYaw((y) => (y + 30 > 180 ? y - 330 : y + 30)); setPhase((v) => (v + 24) % 360); }}>旋转 +30°</Button>
    </Row>

    <Divider />

    <Row gap={10}>
      <Text muted>几何引擎</Text>
      <Select
        items={[
          { value: 'torus', label: '3D 环面纽结 (Torus Knot)' },
          { value: 'lissajous', label: '3D 利萨如结 (Lissajous)' },
          { value: 'maurer', label: '3D 毛勒玫瑰 (Maurer Rose)' },
          { value: 'spiro', label: '3D 万花旋轮 (Spirograph)' }
        ]}
        value={mode}
        onValueChange={(v) => { if (v) setMode(v); }}
      />
      <Spacer />
      <Text muted>光效配色</Text>
      <Select
        items={[
          { value: '#06b6d4', label: '赛博青 Cyan' },
          { value: '#f59e0b', label: '琥珀金 Amber' },
          { value: '#ec4899', label: '霓虹粉 Rose' },
          { value: '#10b981', label: '翡翠绿 Emerald' }
        ]}
        value={accent}
        onValueChange={(v) => { if (v) setAccent(v); }}
      />
    </Row>

    <Column gap={6}>
      <Row gap={10}><Text muted>{`主谐波 P (${'$'}{p})`}</Text><Spacer /><Text muted>{`副谐波 Q (${'$'}{q})`}</Text></Row>
      <Row gap={12}>
        <Slider value={p} min={1} max={9} step={1} onChange={(n) => setP(n)} />
        <Slider value={q} min={1} max={12} step={1} onChange={(n) => setQ(n)} />
      </Row>
      <Row gap={10}><Text muted>{`水平视角 Yaw (${'$'}{yaw}°)`}</Text><Spacer /><Text muted>{`俯仰视角 Pitch (${'$'}{pitch}°)`}</Text></Row>
      <Row gap={12}>
        <Slider value={yaw} min={-180} max={180} step={5} onChange={(n) => setYaw(n)} />
        <Slider value={pitch} min={-80} max={80} step={4} onChange={(n) => setPitch(n)} />
      </Row>
    </Column>

    <Divider />

    <Row gap={10}>
      <Row gap={6}><Switch checked={showShadow} onCheckedChange={(v) => setShowShadow(v)} /><Text muted={!showShadow}>地面阴影</Text></Row>
      <Row gap={6}><Switch checked={showWeb} onCheckedChange={(v) => setShowWeb(v)} /><Text muted={!showWeb}>谐波弦网</Text></Row>
      <Row gap={6}><Switch checked={showAxes} onCheckedChange={(v) => setShowAxes(v)} /><Text muted={!showAxes}>空间网格</Text></Row>
      <Spacer />
      <Button variant="primary" size="small" onClick={() => lody.sendPrompt(`mode=${'$'}{mode}, p=${'$'}{p}, q=${'$'}{q}`)}>导出当前雕塑</Button>
    </Row>
  </Column>
</Card>
```
""".trimIndent()

    val interactiveMarkdown: String = """
Tests `useInterval`, SVG `onPointerDown/Move/Up` + affine shape `onClick`, and all `lody.*` host actions:

```genui
const [running, setRunning] = useState(true)
const [ticks, setTicks] = useState(0)
const [cursor, setCursor] = useState({ x: 180, y: 95, active: false })
const [picked, setPicked] = useState('Tap a shape or drag canvas')
const [hits, setHits] = useState(0)
useInterval(() => { setTicks((t) => t + 1); }, running ? 500 : null)

<Card title="useInterval · SVG Interaction · lody.*">
  <Column gap={10}>
    <Row gap={8}>
      <Badge tone={running ? 'running' : 'neutral'}>{running ? `Live · ${'$'}{ticks} ticks` : `Paused · ${'$'}{ticks}`}</Badge>
      <Spacer />
      <Button size="small" variant="secondary" onClick={() => setRunning((r) => !r)}>{running ? 'Pause' : 'Resume'}</Button>
      <Button size="small" variant="ghost" onClick={() => setTicks(0)}>Reset</Button>
    </Row>

    <Progress value={(ticks * 10) % 100} label="Interval cycle" tone="accent" />

    <svg
      viewBox="0 0 360 190"
      role="img"
      aria-label="Interactive SVG Canvas"
      onPointerDown={(e) => setCursor({ x: Math.round(e.x), y: Math.round(e.y), active: true })}
      onPointerMove={(e) => setCursor({ x: Math.round(e.x), y: Math.round(e.y), active: true })}
      onPointerUp={(e) => setCursor({ x: Math.round(e.x), y: Math.round(e.y), active: false })}
    >
      <rect x="2" y="2" width="356" height="186" rx="10" fill="currentColor" fill-opacity="0.03" stroke="currentColor" stroke-opacity="0.16" stroke-width="1" />
      <g transform="translate(80 95)">
        <circle cx="0" cy="0" r="34" fill="#3b82f6" fill-opacity="0.22" stroke="#3b82f6" stroke-width="2" onClick={() => { setPicked('Blue Circle'); setHits((h) => h + 1); }} />
        <svg:text x="0" y="4" font-size="11" text-anchor="middle" fill="#3b82f6">Circle</svg:text>
      </g>
      <g transform="translate(185 95) rotate(12)">
        <rect x="-36" y="-26" width="72" height="52" rx="8" fill="#10b981" fill-opacity="0.22" stroke="#10b981" stroke-width="2" onClick={() => { setPicked('Rotated Rect'); setHits((h) => h + 1); }} />
        <svg:text x="0" y="4" font-size="11" text-anchor="middle" fill="#10b981">Rect</svg:text>
      </g>
      <g transform="translate(285 95)">
        <polygon points="0,-34 32,26 -32,26" fill="#f59e0b" fill-opacity="0.22" stroke="#f59e0b" stroke-width="2" onClick={() => { setPicked('Amber Triangle'); setHits((h) => h + 1); }} />
        <svg:text x="0" y="14" font-size="10" text-anchor="middle" fill="#f59e0b">Tri</svg:text>
      </g>
      <circle cx={cursor.x} cy={cursor.y} r={cursor.active ? 9 : 5} fill="#ec4899" fill-opacity="0.85" />
      <svg:text x="14" y="22" font-size="9.5" font-family="monospace" opacity="0.72">{`PTR (${'$'}{cursor.x}, ${'$'}{cursor.y}) · ${'$'}{cursor.active ? 'DOWN' : 'IDLE'}`}</svg:text>
      <svg:text x="346" y="22" font-size="9.5" font-family="monospace" text-anchor="end" opacity="0.72">{`HITS: ${'$'}{hits}`}</svg:text>
    </svg>

    <Text muted>{`Picked: ${'$'}{picked}`}</Text>
    <Divider />
    <Row gap={6}>
      <Button size="small" variant="primary" onClick={() => lody.sendPrompt('Run foldable visual check')}>sendPrompt</Button>
      <Button size="small" variant="secondary" onClick={() => lody.fillPrompt('Draft prompt from GenUI')}>fillPrompt</Button>
      <Button size="small" variant="secondary" onClick={() => lody.copy('Copied from Android GenUI')}>copy</Button>
      <Button size="small" variant="secondary" onClick={() => lody.toast('GenUI toast ok', 'success')}>toast</Button>
      <Button size="small" variant="secondary" onClick={() => lody.openFile('README.md', 12)}>openFile</Button>
      <Button size="small" variant="secondary" onClick={() => lody.openToday('2026-12-29', 'node-1')}>openToday</Button>
      <Button size="small" variant="secondary" onClick={() => lody.downloadText('genui-report.txt', 'Android GenUI probe export')}>downloadText</Button>
    </Row>
  </Column>
</Card>
```
""".trimIndent()

    val catalogMarkdown: String = """
```genui
{@state const [tab, setTab] = useState('overview')}
{@state const [seg, setSeg] = useState('week')}
{@state const [plan, setPlan] = useState('pro')}
{@state const [name, setName] = useState('Foldable V2545A')}
{@state const [count, setCount] = useState(3)}
{@state const [agree, setAgree] = useState(true)}

<Column gap={12}>
  <Grid cols={4} gap={8}>
    <Stat label="Throughput" value="1.42k" delta="+12%" tone="success" />
    <Stat label="Frame P95" value="8.4ms" delta="-1.2ms" tone="accent" />
    <Stat label="Warnings" value="2" delta="+1" tone="warning" />
    <Stat label="Errors" value="0" tone="neutral" />
  </Grid>

  <Card title="Adaptive Controls & Data Catalog">
    <Column gap={10}>
      <SegmentedControl
        value={seg}
        options={[
          { value: 'day', label: 'Day' },
          { value: 'week', label: 'Week' },
          { value: 'month', label: 'Month' }
        ]}
        onChange={(v) => setSeg(v)}
      />

      <BarChart
        title="Latency by surface (ms)"
        unit="ms"
        showValues={true}
        items={[
          { label: 'Compact', value: 18, tone: 'accent' },
          { label: 'Wide', value: 24, tone: 'success' },
          { label: 'Book', value: 21, tone: 'warning' },
          { label: 'HTML', value: 36, tone: 'danger' }
        ]}
      />

      <Tabs value={tab} onChange={(v) => setTab(v)}>
        <Tabs:Panel value="overview" label="Table">
          <Table>
            <Table:Row header>
              <Table:Cell>Surface</Table:Cell>
              <Table:Cell align="end">Width</Table:Cell>
              <Table:Cell align="center">Status</Table:Cell>
            </Table:Row>
            <Table:Row>
              <Table:Cell>Outer Folded</Table:Cell>
              <Table:Cell align="end">344 dp</Table:Cell>
              <Table:Cell align="center"><Badge tone="success">OK</Badge></Table:Cell>
            </Table:Row>
            <Table:Row>
              <Table:Cell>Inner Portrait</Table:Cell>
              <Table:Cell align="end">711 dp</Table:Cell>
              <Table:Cell align="center"><Badge tone="success">OK</Badge></Table:Cell>
            </Table:Row>
            <Table:Row>
              <Table:Cell>Wide Split</Table:Cell>
              <Table:Cell align="end">456 dp</Table:Cell>
              <Table:Cell align="center"><Badge tone="running">Live</Badge></Table:Cell>
            </Table:Row>
          </Table>
        </Tabs:Panel>
        <Tabs:Panel value="form" label="Form">
          <Column gap={8}>
            <Input label="Device name" value={name} onChange={(v) => setName(v)} />
            <NumberField label="Active HTML cap" value={count} min={1} max={6} onChange={(v) => setCount(v)} />
            <RadioGroup value={plan} onChange={(v) => setPlan(v)} options={[{ value: 'free', label: 'Free' }, { value: 'pro', label: 'Pro' }, { value: 'team', label: 'Team' }]} />
            <Checkbox checked={agree} onChange={(v) => setAgree(v)}>Enable foldable adaptive layout</Checkbox>
          </Column>
        </Tabs:Panel>
        <Tabs:Panel value="flow" label="Flow">
          <Flow>
            <Flow:Node title="Markdown" subtitle="genui / genui-html" />
            <Flow:Arrow label="QuickJS / WebView" />
            <Flow:Node title="Compose Surface" subtitle="Compact / Wide / Book" tone="accent" />
          </Flow>
        </Tabs:Panel>
      </Tabs>

      <Alert tone="info" title="Foldable Responsive Check">
        Verify no clipped buttons, crushed table cells, or trapped vertical scroll in both folded and unfolded states.
      </Alert>
    </Column>
  </Card>
</Column>
```
""".trimIndent()
}
