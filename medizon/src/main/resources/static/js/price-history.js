// Price history chart (/medicines/{id}/price-history): the price over the last 12 months as a step line, or each
// month's range (lowest to highest) with its average. Plain SVG, no library; data comes from the data-mz-ph attribute
// (MedicineController#chartJson). Hover or tap shows the price on that day or in that month.
(function () {
    'use strict';
    const host = document.querySelector('[data-mz-ph-chart]');
    if (!host) return;
    let data;
    try { data = JSON.parse(host.getAttribute('data-mz-ph')); } catch (e) { return; }
    const tip = document.querySelector('[data-mz-ph-tip]');
    const NS = 'http://www.w3.org/2000/svg';
    const DAY = 86400000;
    const rupees = v => '₹' + Number(v).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
    const dayText = d => d.toLocaleDateString('en-IN', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
    const parse = s => { const p = s.split(/[-T:]/).map(Number); return new Date(p[0], p[1] - 1, p[2], p[3] || 0, p[4] || 0, p[5] || 0); };

    const steps = (data.steps || []).map(s => ({ t: parse(s.t), p: Number(s.p) }));
    if (!steps.length) return;
    const now = new Date();
    const from = parse(data.from);
    const tracked = parse(data.trackedSince);
    const start = tracked > from ? new Date(tracked.getFullYear(), tracked.getMonth(), tracked.getDate()) : from;
    const months = data.months || [];
    let view = 'line';

    const el = (name, attrs, parent) => {
        const n = document.createElementNS(NS, name);
        for (const k in attrs) n.setAttribute(k, attrs[k]);
        if (parent) parent.appendChild(n);
        return n;
    };

    /** Price in effect at time t. */
    const priceAt = t => { let p = steps[0].p; for (const s of steps) { if (s.t > t) break; p = s.p; } return p; };

    /** Round gridline values that cover lo..hi: four or five of them. */
    function ticks(lo, hi) {
        const span = hi - lo || 1;
        const raw = span / 4, mag = Math.pow(10, Math.floor(Math.log10(raw)));
        const step = [1, 2, 2.5, 5, 10].map(f => f * mag).find(s => s >= raw) || raw;
        const out = [];
        for (let v = Math.floor(lo / step) * step; v <= hi + step * 0.001; v += step) out.push(+v.toFixed(2));
        return out;
    }

    function yDomain() {
        let lo = Infinity, hi = -Infinity;
        if (view === 'line') steps.forEach(s => { lo = Math.min(lo, s.p); hi = Math.max(hi, s.p); });
        else months.filter(m => m.tracked).forEach(m => { lo = Math.min(lo, m.low); hi = Math.max(hi, m.high); });
        if (!isFinite(lo)) { lo = hi = data.current; }
        const pad = hi > lo ? (hi - lo) * 0.18 : Math.max(hi * 0.06, 1);
        const t = ticks(Math.max(0, lo - pad), hi + pad);
        return [t[0], t[t.length - 1], t];
    }

    function draw() {
        host.querySelectorAll('svg').forEach(n => n.remove());
        hideTip();
        const W = Math.max(280, host.clientWidth), H = W < 520 ? 230 : 290;
        const m = { l: W < 520 ? 52 : 62, r: 14, t: 14, b: 30 };
        const iw = W - m.l - m.r, ih = H - m.t - m.b;
        const svg = el('svg', { viewBox: `0 0 ${W} ${H}`, width: W, height: H, class: 'mz-ph-svg', 'aria-hidden': 'true', focusable: 'false' }, host);
        const [y0, y1, yt] = yDomain();
        const y = v => m.t + ih - (v - y0) / (y1 - y0) * ih;

        // Gridlines and price labels: quiet, behind the data
        const grid = el('g', { class: 'mz-ph-grid' }, svg);
        yt.forEach(v => {
            el('line', { x1: m.l, x2: W - m.r, y1: y(v), y2: y(v) }, grid);
            const lab = el('text', { x: m.l - 8, y: y(v) + 4, 'text-anchor': 'end', class: 'mz-ph-axis' }, grid);
            lab.textContent = '₹' + (v >= 1000 ? Math.round(v).toLocaleString('en-IN') : (v % 1 ? v.toFixed(1) : v));
        });

        if (view === 'line') drawLine(svg, m, iw, ih, y, H);
        else drawBars(svg, m, iw, ih, y, H);
    }

    function monthLabels(svg, xOf, H, every) {
        const g = el('g', {}, svg);
        months.forEach((mo, i) => {
            if (i % every) return;
            const t = el('text', { x: xOf(i), y: H - 9, 'text-anchor': 'middle', class: 'mz-ph-axis' }, g);
            t.textContent = mo.label;
        });
    }

    function drawLine(svg, m, iw, ih, y, H) {
        const t0 = from.getTime(), t1 = now.getTime();
        const x = t => m.l + (t - t0) / (t1 - t0) * iw;
        // Month labels at the middle of each month
        const first = new Date(from.getFullYear(), from.getMonth() + 1, 1);
        const every = iw < 420 ? 2 : 1;
        months.forEach((mo, i) => {
            if (i % every) return;
            const d0 = new Date(first.getFullYear(), first.getMonth() + i, 1), mid = new Date(d0.getFullYear(), d0.getMonth(), 15);
            if (mid.getTime() > t1) return;
            const t = el('text', { x: x(mid.getTime()), y: H - 9, 'text-anchor': 'middle', class: 'mz-ph-axis' }, svg);
            t.textContent = mo.label;
        });

        // The part of the year before tracking began: shaded, no line (nothing is made up)
        if (start > from) {
            el('rect', { x: m.l, y: m.t, width: Math.max(0, x(start.getTime()) - m.l), height: ih, class: 'mz-ph-untracked' }, svg);
        }

        // Step line: flat until each change, then straight up or down
        let d = '', prev = null;
        steps.forEach((s, i) => {
            const sx = x(Math.max(s.t.getTime(), start.getTime())), sy = y(s.p);
            if (i === 0) d += `M${sx},${sy}`;
            else d += `H${sx}V${sy}`;
            prev = s;
        });
        d += `H${x(t1)}`;
        const base = m.t + ih;
        const area = d + `V${base}H${x(Math.max(steps[0].t.getTime(), start.getTime()))}Z`;
        el('path', { d: area, class: 'mz-ph-area' }, svg);
        el('path', { d, class: 'mz-ph-line' }, svg);

        // A dot at each change, and today's price
        steps.forEach((s, i) => { if (i > 0) el('circle', { cx: x(s.t.getTime()), cy: y(s.p), r: 4, class: 'mz-ph-dot' }, svg); });
        el('circle', { cx: x(t1), cy: y(prev.p), r: 5, class: 'mz-ph-dot is-now' }, svg);

        // Crosshair and its dot, moved by the pointer
        const cross = el('line', { y1: m.t, y2: base, class: 'mz-ph-cross', visibility: 'hidden' }, svg);
        const hot = el('circle', { r: 5, class: 'mz-ph-dot is-hot', visibility: 'hidden' }, svg);
        const hit = el('rect', { x: m.l, y: m.t, width: iw, height: ih, class: 'mz-ph-hit' }, svg);
        const move = ev => {
            const r = svg.getBoundingClientRect();
            const px = (ev.clientX - r.left) * (svg.viewBox.baseVal.width / r.width);
            let t = t0 + (Math.min(Math.max(px, m.l), m.l + iw) - m.l) / iw * (t1 - t0);
            if (t < start.getTime()) t = start.getTime();
            const day = new Date(t), p = priceAt(new Date(Math.min(t + DAY - 1, t1)));
            const cx = x(t), cy = y(p);
            cross.setAttribute('x1', cx); cross.setAttribute('x2', cx); cross.setAttribute('visibility', 'visible');
            hot.setAttribute('cx', cx); hot.setAttribute('cy', cy); hot.setAttribute('visibility', 'visible');
            showTip(`<span class="mz-ph-tip-k">${dayText(day)}</span><strong>${rupees(p)}</strong>`, cx / svg.viewBox.baseVal.width, cy / svg.viewBox.baseVal.height);
        };
        hit.addEventListener('pointermove', move);
        hit.addEventListener('pointerdown', move);
        hit.addEventListener('pointerleave', () => { cross.setAttribute('visibility', 'hidden'); hot.setAttribute('visibility', 'hidden'); hideTip(); });
    }

    function drawBars(svg, m, iw, ih, y, H) {
        const n = months.length, slot = iw / n, bw = Math.min(26, slot * 0.46);
        const xOf = i => m.l + slot * i + slot / 2;
        monthLabels(svg, xOf, H, iw < 420 ? 2 : 1);
        months.forEach((mo, i) => {
            const cx = xOf(i);
            const g = el('g', { class: 'mz-ph-month' }, svg);
            if (mo.tracked) {
                // The month's range, lowest to highest (at least a sliver when the price didn't move), and its average
                let top = y(mo.high), bot = y(mo.low);
                if (bot - top < 6) { const c = (top + bot) / 2; top = c - 3; bot = c + 3; }
                el('rect', { x: cx - bw / 2, y: top, width: bw, height: bot - top, rx: 4, class: 'mz-ph-bar' }, g);
                el('line', { x1: cx - bw / 2 - 3, x2: cx + bw / 2 + 3, y1: y(mo.avg), y2: y(mo.avg), class: 'mz-ph-avg' }, g);
            } else {
                el('rect', { x: cx - bw / 2, y: m.t + ih - 3, width: bw, height: 3, rx: 1.5, class: 'mz-ph-bar is-empty' }, g);
            }
            // Hit target: the whole column, wider than the bar
            const hit = el('rect', { x: m.l + slot * i, y: m.t, width: slot, height: ih, class: 'mz-ph-hit' }, g);
            const show = () => {
                svg.querySelectorAll('.mz-ph-month.is-on').forEach(n => n.classList.remove('is-on'));
                g.classList.add('is-on');
                const html = mo.tracked
                    ? `<span class="mz-ph-tip-k">${mo.label}</span><strong>${rupees(mo.avg)}</strong> <span class="mz-ph-tip-s">average</span>`
                      + `<span class="mz-ph-tip-r">${mo.low === mo.high ? 'No change' : rupees(mo.low) + ' – ' + rupees(mo.high)}`
                      + (mo.changes ? ` · ${mo.changes} change${mo.changes === 1 ? '' : 's'}` : '') + '</span>'
                    : `<span class="mz-ph-tip-k">${mo.label}</span><span class="mz-ph-tip-s">Not tracked yet</span>`;
                showTip(html, cx / svg.viewBox.baseVal.width, (mo.tracked ? y(mo.high) : m.t + ih) / svg.viewBox.baseVal.height);
            };
            hit.addEventListener('pointerenter', show);
            hit.addEventListener('pointerdown', show);
            hit.addEventListener('pointerleave', () => { g.classList.remove('is-on'); hideTip(); });
        });
        // Key for the two marks (the only place they're explained)
        const key = el('g', { class: 'mz-ph-key' }, svg);
        el('rect', { x: m.l, y: 2, width: 10, height: 10, rx: 3, class: 'mz-ph-bar' }, key);
        const k1 = el('text', { x: m.l + 15, y: 11, class: 'mz-ph-axis' }, key); k1.textContent = 'Lowest to highest';
        const kx = m.l + 15 + k1.getComputedTextLength() + 16;
        el('line', { x1: kx, x2: kx + 12, y1: 7, y2: 7, class: 'mz-ph-avg' }, key);
        const k2 = el('text', { x: kx + 17, y: 11, class: 'mz-ph-axis' }, key); k2.textContent = 'Average';
    }

    // Tooltip: placed over the chart at fractions (fx, fy) of its size, kept inside the card
    function showTip(html, fx, fy) {
        if (!tip) return;
        tip.innerHTML = html;
        tip.hidden = false;
        const box = host.getBoundingClientRect(), card = host.offsetParent ? host.offsetParent.getBoundingClientRect() : box;
        const left = box.left - card.left + fx * box.width, top = box.top - card.top + fy * box.height;
        const w = tip.offsetWidth, h = tip.offsetHeight;
        tip.style.left = Math.min(Math.max(left - w / 2, 8), card.width - w - 8) + 'px';
        tip.style.top = Math.max(top - h - 14, 8) + 'px';
    }
    function hideTip() { if (tip) tip.hidden = true; }

    document.querySelectorAll('[data-mz-ph-view]').forEach(b => b.addEventListener('click', () => {
        view = b.getAttribute('data-mz-ph-view');
        document.querySelectorAll('[data-mz-ph-view]').forEach(o => o.setAttribute('aria-selected', String(o === b)));
        draw();
    }));
    let width = host.clientWidth;
    window.addEventListener('resize', () => { if (host.clientWidth !== width) { width = host.clientWidth; draw(); } });
    draw();
})();
