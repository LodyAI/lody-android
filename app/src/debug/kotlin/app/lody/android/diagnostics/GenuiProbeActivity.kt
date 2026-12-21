package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.lody.android.chat.MarkdownBlock
import app.lody.android.chat.MarkdownBlockSplitter
import app.lody.android.chat.genui.LocalGenuiSendPrompt
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme

/**
 * Debug-only interactive probe rendering a multi-control GenUI surface (3D harmonic SVG viewport,
 * presets, Selects, Sliders, Switches, SendPrompt), inline Markdown `<Icon>` / `<Badge>` tags,
 * and visual catalog components (`Stat`, `BarChart`, `Flow`, `Mock`).
 *
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.GenuiProbeActivity
 * Add `--ez dark true` to inspect the dark palette.
 */
class GenuiProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val forceDark = intent.getBooleanExtra("dark", false)
        setContent {
            val dark = forceDark || isSystemInDarkTheme()
            LodyTheme(darkTheme = dark) { GenuiProbeScreen(dark) }
        }
    }
}

@Composable
private fun GenuiProbeScreen(isDark: Boolean) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var lastPrompt by remember { mutableStateOf<String?>(null) }
    val blocks = remember { MarkdownBlockSplitter.split(GenuiProbeMarkdown) }

    CompositionLocalProvider(LocalGenuiSendPrompt provides { lastPrompt = it }) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgBase)
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Text(
                text = "GenUI probe · ${if (isDark) "dark" else "light"}",
                style = type.headline,
                color = colors.textPrimary,
            )
            lastPrompt?.let { sent ->
                Text(
                    text = "sendPrompt: $sent",
                    style = type.footnote,
                    color = colors.accentFg,
                )
            }
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                    blocks.forEach { block ->
                        MarkdownBlock(text = block)
                    }
                }
            }
        }
    }
}

private val GenuiProbeMarkdown = """
Status: <Badge tone="success">Ready</Badge> <Icon name="sparkles" size={16} color="accent" /> Interactive GenUI surface inside transcript selection:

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
