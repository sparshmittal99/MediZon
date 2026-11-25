/*
 * Android app only, in <head> so it runs before the page paints (AppPageCache). Back shows a kept copy of the page;
 * if that copy was built for an account the phone isn't signed in as now (signed out, another account, or a staff
 * account the phone can't vouch for), the page stays invisible until app.js has asked the server: then it shows,
 * or is replaced by a fresh one. Nobody glimpses someone else's orders or addresses.
 */
(() => {
    const app = window.MediZonApp;
    if (!app) return;
    const meta = (name) => { const m = document.querySelector(`meta[name="${name}"]`); return m ? m.content : null; };
    if (meta('mz_page_key') === null) return;
    const owner = meta('mz_page_user') || '';
    const root = document.documentElement;
    let hidden = false, failsafe = null;

    const guard = () => {
        let linked = '';
        try { linked = String(app.linkedAccount() || ''); } catch (e) { /* treat as not signed in */ }
        if (!owner || owner === linked) return;   // a visitor's page, or the signed-in customer's own: show at once
        hidden = true;
        root.style.visibility = 'hidden';
        // app.js didn't answer (failed to load?): never leave a blank screen, load the page afresh
        clearTimeout(failsafe);
        failsafe = setTimeout(() => { if (hidden) location.replace(location.href); }, 5000);
    };
    window.mzKept = {
        hidden: () => hidden,
        show: () => { hidden = false; clearTimeout(failsafe); root.style.visibility = ''; },
    };

    const nav = performance.getEntriesByType ? performance.getEntriesByType('navigation')[0] : null;
    if (nav && nav.type === 'back_forward') guard();
    // Restored whole from the back/forward cache (if the WebView ever keeps pages that way)
    window.addEventListener('pageshow', (e) => { if (e.persisted) guard(); });
})();
