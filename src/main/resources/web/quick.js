/*
 * Quick solver: flies a rocket in the browser from a QuickModel (thrust and mass against time, drag coefficient against
 * Mach read off one OpenRocket flight, parachute Cd x area, deployment delay, launch rail). A point mass that always
 * points into the relative wind (infinitely stable), RK4 at 10 ms to apogee or deployment, then OpenRocket's landing
 * model (only the parachutes' drag) at 20 ms. ISA lapse rate from the launch temperature and pressure; wind grows with
 * height as (h / 10 m)^0.14 at the app's wind levels, with no gusts. A flight takes a few milliseconds.
 */
const Quick = (() => {
  const G = 9.80665, R = 287.053, LAPSE = 0.0065;

  function interp(tab, x) {
    if (!tab || !tab.length) return NaN;
    if (x <= tab[0][0]) return tab[0][1];
    const n = tab.length;
    if (x >= tab[n - 1][0]) return tab[n - 1][1];
    let lo = 0, hi = n - 1;
    while (hi - lo > 1) { const m = (lo + hi) >> 1; if (tab[m][0] <= x) lo = m; else hi = m; }
    const f = (x - tab[lo][0]) / (tab[hi][0] - tab[lo][0]);
    return tab[lo][1] + (tab[hi][1] - tab[lo][1]) * f;
  }

  /** Column {@code col} of a [x, y1, y2...] table at x. */
  function interpCol(tab, x, col) { return interp(tab.map((r) => [r[0], r[col]]), x); }

  /** OpenRocket's axial drag multiplier against angle of attack: 1 to 1.3 by 17 degrees, then down to 0 at 90. */
  function axialMul(a) {
    const a17 = 17 * Math.PI / 180, b = Math.PI / 2;
    if (a > b) a = Math.PI - a;
    if (a < a17) { const s = a / a17; return 1 + 0.3 * (3 * s * s - 2 * s * s * s); }
    const u = (b - a) / (b - a17); return 5.2 * u * u * u - 3.9 * u * u * u * u;
  }

  function atmosphere(h, T0, p0) {
    const T = Math.max(150, T0 - LAPSE * h), p = p0 * Math.pow(T / T0, G / (R * LAPSE));
    return { rho: p / (R * T), a: Math.sqrt(1.4 * R * T) };
  }

  /**
   * opts: windAvg (m/s), windDir (deg, blowing from), tempC, pressureMbar, massDeltaKg (added at the ballast, + or -),
   * delayS (override the deployment delay after burnout), chuteScale (multiplies Cd x area), dragScale.
   * Returns apogeeM, apogeeS, timeS, railSpeed, maxSpeed, deployS, deploySpeed, landingSpeed, driftM, driftBearing, and
   * the trajectory when opts.track.
   */
  function fly(model, opts = {}) {
    const windAvg = opts.windAvg ?? 0, dir = (opts.windDir ?? 0) * Math.PI / 180;
    const T0 = (opts.tempC ?? 15) + 273.15, p0 = (opts.pressureMbar ?? 1013.25) * 100;
    const dm = opts.massDeltaKg ?? 0, dragScale = opts.dragScale ?? 1, cdA = model.chuteCdA * (opts.chuteScale ?? 1);
    const A = model.refArea, thr = model.thrust, mass = model.mass;
    const tBurn = model.burnoutS ?? (thr.length ? thr[thr.length - 1][0] : 0);
    const delay = opts.delayS ?? model.deployDelayS;
    const atApogee = opts.delayS === undefined && (model.deployAtApogee || delay === null || delay === undefined);
    const tDeploy = atApogee ? Infinity : tBurn + delay;
    const mAt = (t) => (t >= mass[mass.length - 1][0] ? model.burnoutMassKg : interp(mass, t)) + dm;
    const fAt = (t) => (t > tBurn + 0.05 ? 0 : Math.max(0, interp(thr, t)));
    // The flight happens in the vertical plane of the wind: x downwind, z up. Wind as the app gives OpenRocket: levels at
    // 0, 10, 25 ... 2000 m with (h / 10 m)^0.14 of the average, linear in between (so it is light in the first 10 m).
    const levels = [0, 10, 25, 50, 100, 200, 500, 1000, 2000].map((h) => [h, h <= 0 ? 0 : windAvg * Math.pow(h / 10, 0.14)]);
    const W = (h) => interp(levels, Math.max(0, h));
    const cdAt = (F, M) => { const tab = F > 0 && model.cdBoost.length ? model.cdBoost : model.cdCoast.length ? model.cdCoast : model.cdBoost; return interp(tab, M) * dragScale; };
    // Pitch (OpenRocket's model): restoring moment q A CNa a (Xcp - Xcg), damping C (w / V)^2 q A Lref with OpenRocket's
    // body and fin terms (x3 as in its BarrowmanCalculator), inertia and CG from the flight; ballast moves neither.
    const pitch = !!model.cnAlpha && model.cg && model.cg.length && model.inertia && model.inertia.length;
    const dampMul = (cg) => {
      const d = model.damping || {}, L = d.bodyLength || 0;
      let mul = 0.275 * (d.bodyDiameter || 0) / (A * model.refLength) * (Math.pow(cg, 4) + Math.pow(L - cg, 4));
      for (const f of d.fins || []) mul += 0.6 * f.n * f.area * Math.pow(Math.abs(f.xMid - cg), 3) / (A * model.refLength);
      return 3 * mul;
    };
    const ra = (model.rodAngleDeg || 0) * Math.PI / 180, th0 = -ra; // tilted into the wind (upwind is -x)
    const track = opts.track ? [] : null;

    let t = 0, s = [0, 0, 0, 0, th0, 0]; // x, z, vx, vz, theta (from vertical, + leans downwind), omega
    let onRail = true, railSpeed = NaN, maxSpeed = 0, apogee = 0, apogeeS = NaN;
    const deriv = (t, y) => {
      const [x, z, vx, vz, th, om] = y, m = mAt(t), F = fAt(t);
      const { rho, a } = atmosphere(z, T0, p0);
      const ux = Math.sin(th), uz = Math.cos(th);
      if (onRail) {
        const sp = vx * ux + vz * uz, cd = cdAt(F, Math.abs(sp) / a);
        let acc = (F - 0.5 * rho * sp * Math.abs(sp) * cd * A) / m - G * uz;
        if (sp <= 0 && acc < 0) acc = 0; // sits on the pad until thrust exceeds weight
        return [vx, vz, acc * ux, acc * uz, 0, 0];
      }
      const rx = vx - W(z), rz = vz, V = Math.hypot(rx, rz) || 1e-9, q = 0.5 * rho * V * V;
      let ax, az, dom = 0;
      if (pitch && model.cnTable) {
        // OpenRocket's decomposition: thrust and axial drag along the axis (axial drag grows with the angle of attack),
        // normal force across it from its CN(alpha) table, acting at that angle's CP.
        const alpha = Math.atan2(rx * uz - rz * ux, rx * ux + rz * uz), aa = Math.abs(alpha), deg = Math.min(90, aa * 180 / Math.PI);
        const Dax = q * A * cdAt(F, V / a) * axialMul(aa);
        const N = q * A * interpCol(model.cnTable, deg, 1) * Math.sign(alpha), cp = interpCol(model.cnTable, deg, 2);
        ax = (F - Dax) * ux / m - N * uz / m; az = (F - Dax) * uz / m + N * ux / m - G;
        const cg = interp(model.cg, Math.min(t, model.cg[model.cg.length - 1][0])), I = interp(model.inertia, Math.min(t, model.inertia[model.inertia.length - 1][0]));
        const qAL = q * A * model.refLength, restoring = N * (cp - cg);
        const damp = Math.sign(om) * Math.min(dampMul(cg) * (om / V) * (om / V), Math.abs(restoring) / qAL) * qAL;
        dom = (restoring - damp) / I;
        return [vx, vz, ax, az, om, dom];
      }
      const D = q * cdAt(F, V / a) * A;
      ax = -D * rx / V / m; az = -D * rz / V / m - G;
      if (pitch) {
        // Angle of attack, measured from the axis u toward the relative wind r, positive toward n = (uz, -ux).
        const alpha = Math.atan2(rx * uz - rz * ux, rx * ux + rz * uz);
        const N = q * A * model.cnAlpha * Math.sin(alpha);
        // The normal force pushes the body along the crossflow (-N along n) and, acting at the CP behind the CG, turns the
        // nose toward the relative wind.
        ax -= N * uz / m; az += N * ux / m;
        const cg = interp(model.cg, Math.min(t, model.cg[model.cg.length - 1][0])), I = interp(model.inertia, Math.min(t, model.inertia[model.inertia.length - 1][0]));
        const qAL = q * A * model.refLength, restoring = N * (model.cpX - cg);
        const damp = Math.sign(om) * Math.min(dampMul(cg) * (om / V) * (om / V), Math.abs(restoring) / qAL) * qAL;
        dom = (restoring - damp) / I;
        ax += F * ux / m; az += F * uz / m;
      } else {
        ax += F * rx / V / m; az += F * rz / V / m;
      }
      return [vx, vz, ax, az, pitch ? om : 0, dom];
    };
    const dt = 0.01;
    let deployed = false, deployS = NaN, deploySpeed = NaN;
    for (let i = 0; i < 200000; i++) {
      if (t >= tDeploy) { deployed = true; break; }
      const k1 = deriv(t, s), y2 = s.map((v, j) => v + k1[j] * dt / 2), k2 = deriv(t + dt / 2, y2);
      const y3 = s.map((v, j) => v + k2[j] * dt / 2), k3 = deriv(t + dt / 2, y3), y4 = s.map((v, j) => v + k3[j] * dt), k4 = deriv(t + dt, y4);
      s = s.map((v, j) => v + dt / 6 * (k1[j] + 2 * k2[j] + 2 * k3[j] + k4[j]));
      t += dt;
      if (s[1] < 0 && t > 1) break;
      if (s[1] < 0) s[1] = 0;
      const sp = Math.hypot(s[2], s[3]);
      maxSpeed = Math.max(maxSpeed, sp);
      if (onRail && Math.hypot(s[0], s[1]) >= (model.rodLengthM || 0)) {
        onRail = false; railSpeed = sp;
        if (!pitch) s[4] = Math.atan2(s[2], s[3]);
      }
      if (!onRail && !pitch) { const rx = s[2] - W(s[1]); s[4] = Math.atan2(rx, s[3]); }
      if (s[1] > apogee) apogee = s[1];
      if (track && i % 5 === 0) track.push([t, s[1]]);
      if (s[3] < 0 && !onRail && Number.isNaN(apogeeS)) { apogeeS = t; if (atApogee) { deployed = true; break; } }
    }
    if (deployed) { deployS = t; deploySpeed = Math.hypot(s[2], s[3]); }
    // Under the parachute: OpenRocket's landing model, drag of the deployed recovery devices only.
    let [x, z, vx, vz] = s;
    const mDesc = mAt(t), edt = 0.02;
    while (z > 0 && t < 600) {
      const rx = vx - W(z), V = Math.hypot(rx, vz), { rho } = atmosphere(z, T0, p0);
      const k = deployed ? 0.5 * rho * V * cdA / mDesc : 0;
      vx += -k * rx * edt; vz += (-k * vz - G) * edt;
      x += vx * edt; z += vz * edt; t += edt;
      if (z > apogee) apogee = z;
      if (vz < 0 && Number.isNaN(apogeeS)) apogeeS = t;
      if (track && Math.round(t / edt) % 10 === 0) track.push([t, Math.max(0, z)]);
    }
    const over = vz < 0 ? -z / vz : 0;
    t -= over; x -= vx * over;
    // Downwind is opposite the direction the wind blows from.
    const east = -Math.sin(dir) * x, north = -Math.cos(dir) * x;
    return { apogeeM: apogee, apogeeS, timeS: t, railSpeed, maxSpeed, deployS, deploySpeed, landingSpeed: Math.hypot(vx, vz),
      driftM: Math.abs(x), driftBearing: (Math.atan2(east, north) * 180 / Math.PI + 360) % 360, track };
  }

  /** The ballast change (kg) that puts the apogee on targetM, by secant on the quick solver; null if out of reach. */
  function ballastFor(model, targetM, opts = {}) {
    const f = (dm) => fly(model, { ...opts, massDeltaKg: dm }).apogeeM - targetM;
    let a = -0.15, b = 0.3, fa = f(a), fb = f(b);
    if (fa < 0 || fb > 0) return null;
    for (let i = 0; i < 40 && b - a > 1e-5; i++) { const m = (a + b) / 2, fm = f(m); if (fm > 0) { a = m; fa = fm; } else { b = m; fb = fm; } }
    return (a + b) / 2;
  }

  return { fly, ballastFor, interp };
})();
if (typeof module !== 'undefined') module.exports = Quick;
