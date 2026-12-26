/*
 * Android app only: moving between screens the way shopping apps do.
 *
 * Back history (needs the Navigation API; without it links work as on the web):
 *  - a screen is in the history once: filters, tabs inside a screen and forms that come back to it don't add to it
 *  - a tab that's already behind you is gone back to, and going from tab to tab doesn't pile up: Back leads home
 *  - opening the screen you just came from is the same as Back (cart > product > cart)
 * Small forms are sent in the background, so the page stays usable and only the result is loaded.
 * A page starts loading when a finger touches its link, not when it lifts.
 */
(() => {
    if (!window.MediZonApp) return;
    const base = (document.querySelector('meta[name="mz_base"]')?.content || '/').replace(/\/$/, '');
    const loader = window.mzLoader;
    const history2 = window.navigation;
    const able = !!(history2 && history2.entries && history2.currentEntry);
    const at = (u) => { const x = new URL(u, location.href); return x.pathname + x.search; };
    const pathOf = (u) => new URL(u, location.href).pathname;
    const appPath = (u) => pathOf(u).slice(base.length) || '/';
    const query = (u) => (new URL(u, location.href).searchParams.get('q') || '').trim();
    const tabPaths = () => [...document.querySelectorAll('.mz-tabbar a')].map(a => pathOf(a.href));
    const put = (k, v) => { try { sessionStorage.setItem(k, v); } catch (e) { /* no storage */ } };
    const take = (k) => { try { const v = sessionStorage.getItem(k); sessionStorage.removeItem(k); return v; } catch (e) { return null; } };

    // The page fetched ahead of its tap, while the browser may still answer with it: 3 seconds from its reply
    // (AppPageCache), so longer from when it was asked for
    const EARLY_MS = 3000;
    const early = () => {
        try {
            const [when, url] = (sessionStorage.getItem('mzEarly') || '').split(' ');
            return Date.now() - Number(when) < EARLY_MS * 4 ? url : '';
        } catch (e) { return ''; }
    };

    const behind = () => {
        if (!able) return [];
        const all = history2.entries(), i = history2.currentEntry.index;
        return all.slice(0, i).filter(e => e.url).reverse();      // nearest first
    };
    const goBackTo = (entry) => {
        if (loader) loader.back();
        history2.traverseTo(entry.key);
    };

    // ---- Links and scripts opening a page: how it joins the history ----
    let tabTap = 0;
    document.addEventListener('click', (e) => {
        const a = e.target.closest && e.target.closest('.mz-tabbar a');
        if (!a) return;
        // The tab you're on: back to its top, as in any app
        if (at(a.href) === at(location.href)) {
            e.preventDefault();
            window.scrollTo({ top: 0, behavior: document.documentElement.dataset.motion === 'reduce' ? 'auto' : 'smooth' });
            return;
        }
        tabTap = Date.now();
    }, true);

    if (able) history2.addEventListener('navigate', (e) => {
        if (e.navigationType !== 'push' || !e.cancelable || e.formData || e.downloadRequest != null) return;
        const to = e.destination.url;
        if (e.destination.sameDocument || new URL(to).origin !== location.origin || new URL(to).hash) return;
        const byTab = Date.now() - tabTap < 800;
        tabTap = 0;
        const earlier = behind();
        const same = byTab ? earlier.find(x => at(x.url) === at(to)) : earlier[0] && at(earlier[0].url) === at(to) ? earlier[0] : null;
        if (same) {
            e.preventDefault();
            setTimeout(goBackTo, 0, same);
            return;
        }
        const home = appPath(location.href) === '/';
        const swap = byTab ? !home && tabPaths().includes(location.pathname)
            : pathOf(to) === location.pathname && query(to) === query(location.href);
        if (!swap) return;
        e.preventDefault();
        setTimeout(() => location.replace(to), 0);
    });

    /**
     * Shows the page an action led to. {@code done}: this screen is finished with (a saved form, a payment), so it
     * doesn't stay in the history; without it, only a return to the same screen or the one before is folded away.
     */
    const land = (to, done) => {
        const target = pathOf(to);
        if (target === location.pathname) {
            // Same screen with the change on it: where it was scrolled to (app.js puts it back)
            put('mz_soft', new URL(to, location.href).href);
            put('mz_soft_y', String(Math.round(window.scrollY)));
            if (at(to) === at(location.href) && new URL(to, location.href).hash) { location.hash = new URL(to, location.href).hash; location.reload(); return; }
            // The copy fetched as its tab was touched is older than the change: ask the server
            if (at(to) === at(location.href) && at(to) === early()) location.reload(); else location.replace(to);
            return;
        }
        const earlier = behind();
        const same = done ? earlier.find(x => pathOf(x.url) === target) : earlier[0] && pathOf(earlier[0].url) === target ? earlier[0] : null;
        if (same && at(same.url) === at(to)) {
            put('mzFresh', at(to));                 // it's a kept copy: load it with the change (below)
            goBackTo(same);
        } else if (done) location.replace(to);
        else location.href = to;
    };
    // Gone back to after an action: the kept copy is older than the action. A page without a key was just loaded.
    const freshen = () => {
        const want = take('mzFresh');
        if (want === null || want !== at(location.href) || !document.querySelector('meta[name="mz_page_key"]')) return;
        put('mz_soft', location.href);
        put('mz_soft_y', String(Math.round(window.scrollY)));
        location.reload();
    };
    freshen();
    window.addEventListener('pageshow', (e) => { if (e.persisted) freshen(); });

    // ---- Small forms, sent in the background ----
    // Never these: signing in and out, passwords and codes, deleting the account, placing an order
    const PLAIN = /^\/(login|logout|register|verify-.*|forgot-password|reset-password|resend-code|secure-.*|add-phone|account\/(password|delete|two-factor.*)|checkout|checkout\/payment.*|cart\/add)$/;
    // A screen that is only a form: finished with once it's saved
    const FORM_SCREEN = /\/(new|edit|save|return|review)(\/|$)|^\/(profile|billing-address)$/;
    document.addEventListener('submit', (e) => {
        const form = e.target;
        if (e.defaultPrevented || !(form instanceof HTMLFormElement) || form.method !== 'post' || form.target === '_blank') return;
        // A button can send the form somewhere of its own (formaction): "Remove" inside the form that sends them all
        const button = e.submitter;
        const action = (button && button.getAttribute('formaction')) || form.getAttribute('action') || location.href;
        if (new URL(action, location.href).origin !== location.origin || PLAIN.test(appPath(action))) return;
        if (form.matches('[data-mz-ai-busy], [data-mz-rx-quick]') || form.querySelector('input[type="file"]')) return;
        e.preventDefault();
        if (form.dataset.mzSending) return;         // tapped twice
        form.dataset.mzSending = '1';
        const data = new FormData(form);
        if (button && button.name) data.append(button.name, button.value);
        if (loader) loader.submit(form, button);
        const over = (message) => {
            delete form.dataset.mzSending;
            if (loader) loader.hide();
            if (message) window.alert(message);
        };
        fetch(action, { method: 'POST', body: new URLSearchParams(data), credentials: 'same-origin', headers: { 'X-MZ-Soft': '1' } })
            .then(res => {
                const to = res.headers.get('X-MZ-Location');
                if (to) { delete form.dataset.mzSending; land(to, FORM_SCREEN.test(appPath(location.href))); return; }
                if (res.status >= 500) { over('Something went wrong on our side. Please try again.'); return; }
                // Not saved (something to correct on the form, or signed out): the page itself says what, sent the plain way
                if (button && button.name) {
                    const field = Object.assign(document.createElement('input'), { type: 'hidden', name: button.name, value: button.value });
                    form.append(field);
                }
                form.setAttribute('action', action);
                HTMLFormElement.prototype.submit.call(form);
            })
            .catch(() => over(navigator.onLine ? 'Could not reach MediZon. Check your connection and try again.' : 'You’re offline. Try again once you’re connected.'));
    });

    // ---- A head start: the page is asked for as the finger comes down ----
    // Only pages that change nothing by being opened (so not the notifications: that reads them). The reply is good for a few seconds (AppPageCache).
    const READY = /^\/($|medicines(\/[^/]+)?$|cart$|orders(\/[^/]+)?$|plans$|you$|wallet$|account$|addresses$|members$|prescriptions$|support$|help$)/;
    let warmed = '', hold = null;
    document.addEventListener('pointerdown', (e) => {
        const a = e.target.closest && e.target.closest('a[href]');
        if (!a || a.target === '_blank' || a.dataset.bsToggle || navigator.connection?.saveData) return;
        const url = new URL(a.href, location.href);
        if (url.origin !== location.origin || url.hash || !READY.test(appPath(url)) || at(url) === at(location.href) || warmed === at(url)) return;
        if (window.mzCartBusy && window.mzCartBusy()) return;               // its counts would be old
        if (behind().slice(0, 1).some(x => at(x.url) === at(url))) return;  // kept already
        clearTimeout(hold);
        hold = setTimeout(() => {       // a finger that starts scrolling cancels it
            warmed = at(url);
            put('mzEarly', Date.now() + ' ' + warmed);
            setTimeout(() => { warmed = ''; }, EARLY_MS);
            fetch(url.href, { credentials: 'same-origin', headers: { 'X-MZ-Warm': '1' } }).catch(() => {});
        }, 50);
    }, { passive: true });
    document.addEventListener('pointercancel', () => clearTimeout(hold), { passive: true });
    document.addEventListener('click', () => clearTimeout(hold), true);        // tapped faster than that: it's loading anyway

    window.mzNav = { land, able };
})();
