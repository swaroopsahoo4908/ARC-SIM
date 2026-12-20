// Compares the browser's quick solver (quick.js) with OpenRocket on QuickModel files.
// Usage: node src/test/js/quick-validate.js model1.json model2.json ...  (models from POST /api/quick)
const Quick = require('../../main/resources/web/quick.js');
let worstA = 0, worstT = 0;
for (const f of process.argv.slice(2)) {
  const m = JSON.parse(require('fs').readFileSync(f, 'utf8')), ref = m.reference;
  const t0 = process.hrtime.bigint();
  const r = Quick.fly(m, { windAvg: ref.windAvg, windDir: ref.windDir, tempC: ref.tempC, pressureMbar: ref.pressureMbar });
  const ms = Number(process.hrtime.bigint() - t0) / 1e6;
  const ea = 100 * (r.apogeeM / ref.apogeeM - 1), et = 100 * (r.timeS / ref.timeS - 1);
  worstA = Math.max(worstA, Math.abs(ea)); worstT = Math.max(worstT, Math.abs(et));
  console.log(`${require('path').basename(f).padEnd(16)} apogee ${r.apogeeM.toFixed(1)} vs ${ref.apogeeM.toFixed(1)} m (${ea >= 0 ? '+' : ''}${ea.toFixed(2)}%)  time ${r.timeS.toFixed(2)} vs ${ref.timeS.toFixed(2)} s (${et >= 0 ? '+' : ''}${et.toFixed(2)}%)  ${ms.toFixed(1)} ms`);
}
console.log(`worst: apogee ${worstA.toFixed(2)}%, time ${worstT.toFixed(2)}%`);
process.exit(worstA <= 2 && worstT <= 2 ? 0 : 1);
