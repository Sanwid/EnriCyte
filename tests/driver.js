// Usage: node driver.js case.json  → loads files into the GUI, applies settings, clicks "Download everything", writes result JSON.
const { chromium } = require('playwright'); const fs = require('fs'); const path = require('path');
(async () => {
  const c = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  const b = await chromium.launch(); const p = await b.newPage({ viewport: { width: 1400, height: 1000 }, acceptDownloads: true });
  const errs = []; p.on('pageerror', e => errs.push(e.message)); p.on('console', m => { if (m.type() === 'error') errs.push(m.text()); });
  await p.goto('file://' + path.resolve(__dirname, '../enrichr_to_cytoscape.html'));
  const t0 = Date.now();
  for (const f of c.files) { await p.setInputFiles('#file', f); await p.waitForTimeout(200); }
  const loadMs = Date.now() - t0;
  const s = c.settings || {};
  if (s.metric) await p.selectOption('#metric', s.metric);
  if (s.minGenes) { await p.fill('#minGenes', String(s.minGenes)); await p.dispatchEvent('#minGenes', 'change'); }
  if (s.topN) { await p.fill('#topN', String(s.topN)); await p.dispatchEvent('#topN', 'change'); }
  if (s.geneMode) await p.selectOption('#geneMode', s.geneMode);
  if (s.geneMetric) await p.selectOption('#geneMetric', s.geneMetric);
  if (s.hubPct) { await p.fill('#hubPct', String(s.hubPct)); await p.dispatchEvent('#hubPct', 'change'); }
  if (s.cut) { await p.fill('#cut', s.cut); await p.dispatchEvent('#cut', 'change'); }
  await p.waitForTimeout(300);
  const out = { loadMs, errs, load: await p.$eval('#loadMsg', e => e.innerText), filter: await p.$eval('#filterMsg', e => e.innerText),
    cutInvalid: await p.$eval('#cut', e => e.classList.contains('invalid')), exportDisabled: await p.$eval('#exAll', e => e.disabled),
    nTerms: +(await p.$eval('#sTerms', e => e.textContent)) };
  if (!out.exportDisabled) {
    const t1 = Date.now();
    const dl = p.waitForEvent('download', { timeout: 300000 }).catch(() => null);
    const fail = p.waitForFunction(() => /FAILED|Error:/.test(document.getElementById('verify').innerText), null, { timeout: 300000 }).then(() => null).catch(() => null);
    await p.click('#exAll');
    const d = await Promise.race([dl, fail]);
    out.exportMs = Date.now() - t1;
    if (d) { await d.saveAs(c.out + '.zip'); out.zip = c.out + '.zip'; }
    out.verify = await p.$eval('#verify', e => e.innerText);
  }
  fs.writeFileSync(c.out + '.json', JSON.stringify(out, null, 1));
  await b.close();
})().catch(e => { console.error(e); process.exit(1); });
