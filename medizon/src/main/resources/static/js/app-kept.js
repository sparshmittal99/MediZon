/*
 * Android app only, in <head> so it runs before the page paints.
 *
 * 1. Back passes over screens a shopping app wouldn't stop at: the same screen again (a form that came back to its own
 *    page, signing in), and the cart and checkout of an order that's already placed.
 * 2. Back shows a kept copy of the page (AppPageCache). If that copy was built for an account the phone isn't signed
 *    in as now (signed out, another account, or a staff account the phone can't vouch for), it stays invisible until
 *    app.js has asked the server: then it shows, or is replaced by a fresh one. Nobody glimpses someone else's orders.
 * 3. The bell's number on that copy may have been read since: it waits for medizon.js to put the last known one there.
 */
(() => {
    const app = window.MediZonApp;
    if (!app) return;
    const meta = (name) => { const m = document.querySelector(`meta[name="${name}"]`); return m ? m.content : null; };
    const root = document.documentElement;
    const store = {
        get(k) { try { return sessionStorage.getItem(k); } catch (e) { return null; } },
        set(k, v) { try { if (v === null) sessionStorage.removeItem(k); else sessionStorage.setItem(k, v); } catch (e) { /* no storage */ } },
    };
    const base = (meta('mz_base') || '/').replace(/\/$/, '');
    const nav = performance.getEntriesByType ? performance.getEntriesByType('navigation')[0] : null;
    const byBack = !!nav && nav.type === 'back_forward';

    // ---- 1. Screens Back passes over ----
    const BUYING = /^\/(cart|checkout)(\/|$)/;
    const pass = (back) => {
        const here = location.pathname + location.search;
        const path = location.pathname.slice(base.length) || '/';
        const entry = window.navigation && window.navigation.currentEntry;
        const key = entry ? entry.key : '';
        const [lastKey, last] = (store.get('mzAt') || ' ').split(' ');
        store.set('mzAt', key + ' ' + here);
        if (!back) {
            let from = '';
            try { from = new URL(document.referrer).pathname.slice(base.length); } catch (e) { /* opened fresh */ }
            // An order page reached from checkout: it's placed, and there's nothing to go back to there
            if (/^\/orders(\/|$)/.test(path) && /^\/checkout/.test(from)) store.set('mzBought', '1');
            else if (BUYING.test(path)) store.set('mzBought', null);
            return false;
        }
        const bought = store.get('mzBought') === '1' && BUYING.test(path);
        // The same address on a neighbouring history entry. The same entry again is a return from another site (a bank).
        const again = !!key && here === last && key !== lastKey;
        if (!again && !bought) return false;
        const more = window.navigation ? window.navigation.canGoBack : false;
        if (!more && !bought) return false;            // nothing before it: stay
        root.style.visibility = 'hidden';
        // After an order: straight to the screen before the cart, not through each one
        const before = bought && more ? window.navigation.entries().slice(0, entry.index).reverse()
            .find(e => e.url && !BUYING.test(new URL(e.url).pathname.slice(base.length))) : null;
        if (before) window.navigation.traverseTo(before.key);
        else if (more && !bought) history.back();
        else location.replace(base + '/');
        setTimeout(() => { root.style.visibility = ''; }, 1500);      // it didn't move after all: show the page
        return true;
    };
    const passing = pass(byBack);

    // ---- 2. Someone else's kept page ----
    let hidden = false, failsafe = null;
    const guard = () => {
        if (meta('mz_page_key') === null) return;
        const owner = meta('mz_page_user') || '';
        let linked = '';
        try { linked = String(app.linkedAccount() || ''); } catch (e) { /* treat as not signed in */ }
        if (!owner || owner === linked) return;   // a visitor's page, or the signed-in customer's own: show at once
        hidden = true;
        root.style.visibility = 'hidden';
        // app.js didn't answer (failed to load?): never leave a blank screen, load the page afresh
        clearTimeout(failsafe);
        failsafe = setTimeout(() => { if (hidden) location.reload(); }, 5000);
    };
    window.mzKept = {
        passing: () => passing,
        hidden: () => hidden,
        show: () => { hidden = false; clearTimeout(failsafe); root.style.visibility = ''; },
    };

    // ---- 3. The bell ----
    const path = location.pathname.slice(base.length) || '/';
    if (byBack) {
        if (store.get('mzBell') !== null) root.dataset.mzBell = 'old';
    } else if (path === '/notifications') store.set('mzBell', '0');       // opening the list reads them all

    if (byBack && !passing) guard();
    // Restored whole from memory (the back/forward cache)
    window.addEventListener('pageshow', (e) => { if (e.persisted && !pass(true)) guard(); });
})();
