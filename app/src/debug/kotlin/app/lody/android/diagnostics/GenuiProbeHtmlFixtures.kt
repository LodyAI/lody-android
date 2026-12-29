package app.lody.android.diagnostics

/** Sandboxed `genui-html` probe fixtures exercised by [GenuiProbeActivity]. */
internal object GenuiProbeHtmlFixtures {
    val htmlDashboardSource: String = """
<!doctype html>
<html>
<head>
<title>Live Theme & Bridge Dashboard</title>
<style>
  body { padding: 14px; }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(120px, 1fr)); gap: 10px; margin-bottom: 12px; }
  .kpi { background: var(--lody-surface-secondary); border: 1px solid var(--lody-border); border-radius: var(--lody-radius); padding: 10px 12px; }
  .kpi-label { font-size: 11px; color: var(--lody-text-muted); margin-bottom: 4px; }
  .kpi-value { font-size: 20px; font-weight: 700; color: var(--lody-text); font-variant-numeric: tabular-nums; }
  .kpi-delta { font-size: 11px; color: var(--lody-success); margin-top: 2px; }
  .bar-wrap { height: 8px; border-radius: 99px; background: var(--lody-border); overflow: hidden; margin: 10px 0 12px; }
  .bar-fill { height: 100%; width: 76%; background: var(--lody-accent); border-radius: 99px; transition: width 0.25s ease; }
  .actions { display: flex; flex-wrap: wrap; gap: 8px; }
  button {
    appearance: none; border: 1px solid var(--lody-border); border-radius: 8px;
    background: var(--lody-surface-secondary); color: var(--lody-text);
    padding: 7px 12px; font-size: 12px; font-weight: 600; cursor: pointer;
  }
  button.primary { background: var(--lody-accent); color: var(--lody-on-accent); border-color: transparent; }
  .status { margin-top: 10px; font-size: 11px; color: var(--lody-text-muted); font-family: var(--lody-font-mono); }
</style>
</head>
<body>
  <div class="grid">
    <div class="kpi"><div class="kpi-label">Active Devices</div><div class="kpi-value" id="v1">128</div><div class="kpi-delta">+14.2%</div></div>
    <div class="kpi"><div class="kpi-label">P95 Latency</div><div class="kpi-value" id="v2">42 ms</div><div class="kpi-delta">-8 ms</div></div>
    <div class="kpi"><div class="kpi-label">Sandbox CSP</div><div class="kpi-value">0 net</div><div class="kpi-delta">Isolated</div></div>
  </div>
  <div class="bar-wrap"><div class="bar-fill" id="bar"></div></div>
  <div class="actions">
    <button class="primary" onclick="bump()">Pulse +5%</button>
    <button onclick="window.lody.toast('HTML bridge toast works!', 'success')">Toast</button>
    <button onclick="window.lody.copy('genui-html copied payload')">Copy</button>
    <button onclick="window.lody.fillPrompt('Analyze HTML dashboard metrics')">Fill Prompt</button>
  </div>
  <div class="status" id="meta">Viewport: measuring...</div>
  <script>
    var pct = 76;
    function bump() {
      pct = pct >= 96 ? 32 : pct + 8;
      document.getElementById('bar').style.width = pct + '%';
      document.getElementById('v1').textContent = String(100 + pct);
    }
    function syncMeta() {
      document.getElementById('meta').textContent =
        'width=' + Math.round(document.documentElement.clientWidth) + 'px · innerHeight=' + window.innerHeight + 'px';
    }
    syncMeta();
    window.addEventListener('resize', syncMeta);
  </script>
</body>
</html>
""".trimIndent()

    val htmlCanvasSource: String = """
<!doctype html>
<html>
<head>
<title>Interactive Canvas & 100vh Pinning</title>
<style>
  body { padding: 12px; }
  .hero { min-height: 75vh; display: flex; flex-direction: column; gap: 8px; }
  canvas { width: 100%; height: 170px; border-radius: 10px; border: 1px solid var(--lody-border); background: var(--lody-surface-secondary); touch-action: none; display: block; }
  .row { display: flex; justify-content: space-between; align-items: center; font-size: 12px; color: var(--lody-text-muted); }
</style>
</head>
<body>
  <div class="hero">
    <div class="row"><span>Drag on canvas to draw ripples</span><span id="pt">ready</span></div>
    <canvas id="c" width="600" height="340"></canvas>
  </div>
  <script>
    const c = document.getElementById('c');
    const ctx = c.getContext('2d');
    const rings = [{ x: 180, y: 160, r: 44 }, { x: 410, y: 170, r: 58 }];
    function draw() {
      ctx.clearRect(0, 0, c.width, c.height);
      const accent = getComputedStyle(document.documentElement).getPropertyValue('--lody-accent').trim() || '#3b82f6';
      for (const g of rings) {
        ctx.beginPath();
        ctx.arc(g.x, g.y, g.r, 0, Math.PI * 2);
        ctx.strokeStyle = accent;
        ctx.lineWidth = 3;
        ctx.stroke();
      }
    }
    draw();
    c.addEventListener('pointerdown', (e) => {
      const r = c.getBoundingClientRect();
      const x = ((e.clientX - r.left) / r.width) * c.width;
      const y = ((e.clientY - r.top) / r.height) * c.height;
      rings.push({ x, y, r: 28 + (rings.length % 4) * 12 });
      if (rings.length > 12) rings.shift();
      document.getElementById('pt').textContent = Math.round(x) + ',' + Math.round(y);
      draw();
    });
  </script>
</body>
</html>
""".trimIndent()

    val htmlCompactSourceA: String = """
<!doctype html>
<html><head><title>LRU Card #3 · Token Swatches</title>
<style>
  body { padding: 12px; display: flex; flex-wrap: wrap; gap: 8px; }
  .chip { padding: 6px 10px; border-radius: 999px; font-size: 12px; font-weight: 600; border: 1px solid var(--lody-border); }
</style></head>
<body>
  <span class="chip" style="background:var(--lody-accent);color:var(--lody-on-accent)">Accent</span>
  <span class="chip" style="color:var(--lody-success)">Success</span>
  <span class="chip" style="color:var(--lody-warning)">Warning</span>
  <span class="chip" style="color:var(--lody-danger)">Danger</span>
</body></html>
""".trimIndent()

    val htmlCompactSourceB: String = """
<!doctype html>
<html><head><title>LRU Card #4 · Evicts Card #1</title>
<style>
  body { padding: 12px; color: var(--lody-text); }
  p { margin: 0; color: var(--lody-text-muted); font-size: 12px; }
</style></head>
<body>
  <strong>4th HTML surface mounted</strong>
  <p>Default active limit is 3 — Card #1 above should automatically sleep with a Resume button.</p>
</body></html>
""".trimIndent()
}
