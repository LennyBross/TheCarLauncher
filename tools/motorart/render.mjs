import { chromium } from '/opt/npm-tools/node_modules/playwright/index.mjs';
import fs from 'fs';
const dir = process.argv[2], out = process.argv[3]; fs.mkdirSync(out, { recursive: true });
const b = await chromium.launch({ executablePath: '/usr/bin/google-chrome' });
const p = await b.newPage({ viewport: { width: 1280, height: 540 } });
for (const f of fs.readdirSync(dir).filter(f => f.endsWith('.svg'))) {
  await p.setContent(`<html><body style="margin:0;background:transparent">${fs.readFileSync(dir + '/' + f, 'utf8')}</body></html>`);
  await p.screenshot({ path: `${out}/${f.replace('.svg', '.png')}`, omitBackground: true });
}
await b.close();
