/* MediZon front-end helpers: CSRF-aware fetch, live page updates, notification polling, desktop alerts, confirm dialogs. */
(function () {
    const meta = (name) => document.querySelector(`meta[name="${name}"]`)?.content;
    const base = (meta('mz_base') || '/').replace(/\/$/, '');

    window.mzUrl = (path) => base + path;

    // ---- Admin > Users: a store account needs its store ----
    document.querySelectorAll('[data-mz-new-user]').forEach((form) => {
        const role = form.querySelector('[data-mz-role]');
        const pick = form.querySelector('[data-mz-store-pick]');
        const sync = () => {
            const store = role.value === 'STORE';
            pick.hidden = !store;
            pick.querySelector('select').required = store;
        };
        role.addEventListener('change', sync);
        sync();
    });

    // ---- Admin > Users: "Change password" fills the dialog for the chosen account; the two entries must match ----
    document.getElementById('mzSetPassword')?.addEventListener('show.bs.modal', (e) => {
        const from = e.relatedTarget;
        const form = e.target.querySelector('form[data-mz-set-password]');
        if (!from || !form) return;
        form.action = from.dataset.mzPasswordUrl;
        form.querySelector('[data-mz-password-for]').textContent = from.dataset.mzPasswordName;
        form.reset();
    });
    document.querySelector('form[data-mz-set-password]')?.addEventListener('submit', (e) => {
        const again = e.target.elements.confirmPassword;
        again.setCustomValidity(again.value === e.target.elements.newPassword.value ? '' : "The passwords don't match.");
        if (!e.target.reportValidity()) e.preventDefault();
    });
    document.querySelector('form[data-mz-set-password]')?.addEventListener('input', (e) => {
        if (e.target.name === 'confirmPassword') e.target.setCustomValidity('');
    });

    // ---- no inline handlers (the Content-Security-Policy blocks them): filters that apply on change, print buttons ----
    document.addEventListener('change', (e) => {
        if (e.target.matches && e.target.matches('select[data-mz-autosubmit]')) e.target.form.submit();
        // a date picker: only once a whole, valid day is chosen (typing fires change part-way through)
        if (e.target.matches && e.target.matches('input[type="date"][data-mz-autosubmit]') && e.target.value
            && e.target.checkValidity()) e.target.form.submit();
    });
    // ---- dose history filter popup: show the date / month / year picker for the chosen period ----
    document.addEventListener('change', (e) => {
        if (!(e.target.matches && e.target.matches('[data-mz-hist-filter] input[name="period"]'))) return;
        const period = e.target.value;
        e.target.form.querySelectorAll('[data-mz-hist-for]').forEach((el) => {
            const on = el.dataset.mzHistFor.split(' ').includes(period);
            el.hidden = !on;
            el.querySelectorAll(':scope > input, :scope > select').forEach((f) => { f.disabled = !on; });
        });
    });
    document.addEventListener('click', (e) => {
        if (e.target.closest && e.target.closest('[data-mz-print]')) window.print();
    });
    // A product picture that doesn't load is removed, leaving the placeholder; some may have failed before this ran
    document.addEventListener('error', (e) => {
        if (e.target.matches && e.target.matches('img[data-mz-hide-broken]')) e.target.remove();
    }, true);
    document.querySelectorAll('img[data-mz-hide-broken]').forEach(img => { if (img.complete && img.naturalWidth === 0) img.remove(); });

    // ---- Orders and Returns "Filter": a year's months on demand, single days as removable chips, Clear ----
    document.querySelectorAll('form[data-mz-period]').forEach((form) => {
        const yearPick = form.querySelector('[data-mz-period-year]');
        yearPick?.addEventListener('change', () => {
            form.querySelectorAll('.mz-period-months').forEach(g => { g.hidden = g.dataset.year !== yearPick.value; });
        });
        const day = form.querySelector('[data-mz-period-date]');
        const days = form.querySelector('[data-mz-period-dates]');
        const addDay = () => {
            const v = day.value;
            if (!v || days.querySelector(`input[value="${v}"]`)) { day.value = ''; return; }
            const tag = document.createElement('span');
            tag.className = 'mz-period-tag';
            const input = Object.assign(document.createElement('input'), { type: 'hidden', name: 'date', value: v });
            const label = Object.assign(document.createElement('span'), {
                textContent: new Date(v + 'T00:00').toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' }) });
            const remove = Object.assign(document.createElement('button'), { type: 'button', className: 'btn-close' });
            remove.setAttribute('data-mz-period-remove', '');
            remove.setAttribute('aria-label', 'Remove date');
            tag.append(input, label, remove);
            days.append(tag);
            day.value = '';
        };
        form.querySelector('[data-mz-period-add]')?.addEventListener('click', addDay);
        day?.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); addDay(); } });
        form.addEventListener('click', (e) => {
            if (e.target.closest('[data-mz-period-remove]')) e.target.closest('.mz-period-tag').remove();
            if (e.target.closest('[data-mz-period-clear]')) {
                form.querySelectorAll('input[type="checkbox"]').forEach(c => { c.checked = false; });
                days.replaceChildren();
                form.submit();
            }
        });
        // A day picked but not added yet still counts on Apply
        form.addEventListener('submit', () => { if (day?.value) addDay(); });
    });

    // ---- card rows that scroll sideways: arrows, the left one only once scrolled, the right one until the end ----
    document.querySelectorAll('.mz-rail').forEach((rail) => {
        const wrap = document.createElement('div');
        wrap.className = 'mz-rail-wrap';
        rail.before(wrap);
        wrap.append(rail);
        const arrow = (dir) => {
            const b = document.createElement('button');
            b.type = 'button';
            b.className = 'mz-rail-arrow mz-rail-' + dir;
            b.setAttribute('aria-label', dir === 'prev' ? 'Scroll back' : 'Scroll for more');
            b.innerHTML = `<i class="bi bi-chevron-${dir === 'prev' ? 'left' : 'right'}" aria-hidden="true"></i>`;
            b.addEventListener('click', () => rail.scrollBy({ left: (dir === 'prev' ? -1 : 1) * rail.clientWidth * 0.85, behavior: 'smooth' }));
            wrap.append(b);
            return b;
        };
        const prev = arrow('prev'), next = arrow('next');
        const sync = () => {
            const max = rail.scrollWidth - rail.clientWidth;
            prev.hidden = rail.scrollLeft <= 4;
            next.hidden = rail.scrollLeft >= max - 4;
        };
        rail.addEventListener('scroll', sync, { passive: true });
        window.addEventListener('resize', sync);
        rail.querySelectorAll('img').forEach(img => img.addEventListener('load', sync));
        sync();
    });

    // ---- store catalogue "Add products": find products by code or name, collect them, add them together ----
    document.querySelectorAll('[data-mz-add-products]').forEach((box) => {
        const input = box.querySelector('[data-mz-pick-input]');
        const results = box.querySelector('[data-mz-pick-results]');
        const rows = box.querySelector('[data-mz-pick-rows]');
        const table = box.querySelector('[data-mz-pick-table]');
        const empty = box.querySelector('[data-mz-pick-empty]');
        const submit = box.querySelector('[data-mz-pick-submit]');
        const chosen = () => new Set([...rows.querySelectorAll('input[name="medicineId"]')].map(i => i.value));
        const sync = () => {
            const n = rows.children.length;
            table.hidden = n === 0;
            empty.hidden = n > 0;
            submit.disabled = n === 0;
            submit.textContent = n > 1 ? `Add ${n} products` : 'Add product';
        };
        const cell = (text, cls) => Object.assign(document.createElement('td'), { textContent: text, className: cls || '' });
        const pick = (p) => {
            if (chosen().has(String(p.id))) return;
            const tr = document.createElement('tr');
            const name = cell(p.name);
            if (p.rx) name.insertAdjacentHTML('beforeend', ' <span class="mz-rx position-static ms-1">Rx</span>');
            if (p.manufacturer) name.append(Object.assign(document.createElement('div'), { className: 'small text-muted', textContent: p.manufacturer }));
            const stock = document.createElement('td');
            stock.append(Object.assign(document.createElement('input'), { type: 'number', name: 'stock', min: 0, value: 0,
                className: 'form-control form-control-sm', ariaLabel: 'Stock of ' + p.name }));
            const expiry = document.createElement('td');
            expiry.append(Object.assign(document.createElement('input'), { type: 'date', name: 'expiryDate',
                className: 'form-control form-control-sm', ariaLabel: 'Batch expiry of ' + p.name }));
            const remove = document.createElement('td');
            remove.className = 'text-end';
            const btn = Object.assign(document.createElement('button'), { type: 'button', className: 'btn btn-sm btn-link text-danger', textContent: 'Remove' });
            btn.setAttribute('aria-label', 'Remove ' + p.name);
            btn.addEventListener('click', () => { tr.remove(); sync(); input.focus(); });
            remove.append(btn, Object.assign(document.createElement('input'), { type: 'hidden', name: 'medicineId', value: p.id }));
            tr.append(cell(p.code || '–', 'mz-code text-nowrap'), name, stock, expiry, remove);
            rows.append(tr);
            sync();
        };
        let timer, last = '';
        const show = (list, q) => {
            results.replaceChildren();
            const taken = chosen();
            const fresh = list.filter(p => !taken.has(String(p.id)));
            if (fresh.length === 0) {
                results.append(Object.assign(document.createElement('div'), { className: 'mz-pick-none',
                    textContent: list.length ? 'Already chosen.' : `Nothing this store doesn't already sell matches "${q}".` }));
            }
            fresh.forEach((p) => {
                const b = Object.assign(document.createElement('button'), { type: 'button', className: 'mz-pick-item' });
                b.setAttribute('role', 'option');
                b.append(Object.assign(document.createElement('span'), { className: 'mz-code', textContent: p.code || '–' }),
                    Object.assign(document.createElement('span'), { className: 'flex-grow-1', textContent: p.name + (p.rx ? ' (Rx)' : '') }),
                    Object.assign(document.createElement('span'), { className: 'small text-muted', textContent: '₹' + Number(p.price).toFixed(2) }));
                b.addEventListener('click', () => { pick(p); b.remove(); if (!results.querySelector('.mz-pick-item')) results.hidden = true; });
                results.append(b);
            });
            results.hidden = false;
        };
        const search = async () => {
            const q = input.value.trim();
            if (q === last) return;
            last = q;
            if (!q) { results.hidden = true; return; }
            try {
                const res = await fetch(box.dataset.mzLookup + '&q=' + encodeURIComponent(q), { credentials: 'same-origin' });
                if (!res.ok || input.value.trim() !== q) return;
                show(await res.json(), q);
            } catch (ignored) { /* offline: try again on the next key */ last = ''; }
        };
        input.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(search, 200); });
        // Enter picks the first match instead of posting the form
        input.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') { e.preventDefault(); results.querySelector('.mz-pick-item')?.click(); }
            if (e.key === 'Escape') results.hidden = true;
        });
        document.addEventListener('click', (e) => { if (!box.querySelector('.mz-product-pick').contains(e.target)) results.hidden = true; });
        input.addEventListener('focus', () => { if (results.children.length) results.hidden = false; });
        sync();
    });

    // ---- checkout: prices, stores and delivery times depend on the address, so changing it reloads the summary ----
    document.addEventListener('change', (e) => {
        const r = e.target;
        if (r.matches && r.matches('input[name="addressId"][form="placeOrder"]')) {
            location.replace(mzUrl('/checkout?address=' + encodeURIComponent(r.value)));
        }
    });

    // ---- monitoring: JavaScript errors and page load times go to Admin > Monitoring ----
    // Sent as plain text with sendBeacon, so a report survives the page being closed. A page reports at most 5 errors.
    const beacon = (path, body) => {
        const data = JSON.stringify(body);
        try {
            if (navigator.sendBeacon && navigator.sendBeacon(mzUrl(path), new Blob([data], { type: 'text/plain' }))) return;
        } catch (ignored) { /* fall through to fetch */ }
        fetch(mzUrl(path), { method: 'POST', body: data, keepalive: true, credentials: 'same-origin',
            headers: { 'Content-Type': 'text/plain' } }).catch(() => {});
    };
    let errorsSent = 0;
    const reportError = (report) => {
        if (errorsSent++ < 5) beacon('/api/monitoring/client-error', Object.assign({ page: location.pathname }, report));
    };
    window.addEventListener('error', (e) => {
        if (!e.message) return;                 // a broken image or stylesheet, not a script error
        reportError({ kind: 'error', message: e.message, source: e.filename, line: e.lineno, column: e.colno, stack: e.error?.stack });
    });
    window.addEventListener('unhandledrejection', (e) => {
        const r = e.reason;
        reportError({ kind: 'promise', message: String(r?.message || r), stack: r?.stack });
    });
    window.addEventListener('load', () => setTimeout(() => {
        const nav = performance.getEntriesByType?.('navigation')?.[0];
        if (!nav || nav.loadEventEnd <= 0) return;
        beacon('/api/monitoring/page-timing', { page: location.pathname, ttfb: Math.round(nav.responseStart),
            domReady: Math.round(nav.domContentLoadedEventEnd), load: Math.round(nav.loadEventEnd) });
    }, 0));

    window.mzFetch = function (path, options = {}) {
        const headers = Object.assign({ 'Content-Type': 'application/json' }, options.headers || {});
        const header = meta('_csrf_header'), token = meta('_csrf');
        if (header && token) headers[header] = token;
        return fetch(mzUrl(path), Object.assign({}, options, { headers, credentials: 'same-origin' }));
    };

    // ---- live pages: a page reloads itself when something it shows is changed elsewhere ----
    // The page knows the change version it was built from (meta mz_live). The server sends newer versions over the
    // live connection (and the notification poll); a newer one reloads the page, unless the user is busy with it:
    // typing, a filled-in form, an open dialog or the assistant. Then it waits and reloads once they're done.
    const live = (function () {
        const tag = document.querySelector('meta[name="mz_live"]');
        let version = Number(tag?.content || 0);
        let pending = 0, timer = null, leaving = false;

        const edited = (el) => {
            if (el.disabled || el.type === 'hidden') return false;
            if (el.type === 'file') return el.files.length > 0;
            if (el.type === 'checkbox' || el.type === 'radio') return el.checked !== el.defaultChecked;
            if (el.tagName === 'SELECT') return [...el.options].some(o => o.selected !== o.defaultSelected);
            return el.value !== el.defaultValue;
        };
        const busy = () => {
            const a = document.activeElement;
            if (a && a.matches('textarea, select, [contenteditable="true"], input:not([type=checkbox]):not([type=radio]):not([type=button]):not([type=submit])')) return true;
            if (document.querySelector('.modal.show, .offcanvas.show, .dropdown-menu.show, .mz-bot-panel:not([hidden])')) return true;
            if (document.querySelector('[data-mz-hold-live]')) return true;   // the payment page: never reload mid-payment
            return [...document.querySelectorAll('form input, form textarea, form select')].some(edited);
        };
        window.mzPageBusy = busy;   // the Android app's auto refresh (app.js) waits on the same thing
        function apply() {
            timer = null;
            if (pending <= version || leaving || document.hidden) return;   // hidden tabs catch up when shown
            if (busy()) { timer = setTimeout(apply, 2000); return; }
            location.reload();
        }
        // Leaving the page anyway (a form was sent, a link opened): don't reload over the navigation.
        window.addEventListener('beforeunload', () => { leaving = true; setTimeout(() => { leaving = false; }, 5000); });
        document.addEventListener('visibilitychange', () => { if (!document.hidden && !timer) apply(); });

        return {
            // A newer change exists: wait a moment, so a reply to this page's own request can claim it first
            seen(v) {
                v = Number(v) || 0;
                if (!tag || v <= version) return;
                pending = Math.max(pending, v);
                if (!timer) timer = setTimeout(apply, 800);
            },
            // This page made the change itself and already shows it
            adopt(v) { v = Number(v) || 0; if (v > version) version = v; },
        };
    })();
    window.mzLive = live;
    const nativeFetch = window.fetch.bind(window);
    window.fetch = (...args) => nativeFetch(...args).then(res => {
        const v = res.headers.get('X-MZ-Live');
        if (v) live.adopt(v);
        return res;
    });

    // Number boxes ignore the mouse wheel. Scrolling the page over a focused price box used to step it down a
    // paisa a tick, so an MRP typed as 600 could be saved as 599.81.
    document.addEventListener('wheel', (e) => {
        const el = e.target;
        if (el instanceof HTMLInputElement && el.type === 'number' && document.activeElement === el) el.blur();
    }, { passive: true });

    // ---- in-page toast for new notifications ----
    function toast(item) {
        let wrap = document.querySelector('.mz-toasts');
        if (!wrap) {
            wrap = document.createElement('div');
            wrap.className = 'mz-toasts';
            wrap.setAttribute('aria-live', 'polite');
            document.body.appendChild(wrap);
        }
        const el = document.createElement('div');
        el.className = 'toast show';
        el.setAttribute('role', 'status');
        el.innerHTML = `<div class="toast-header"><i class="bi bi-bell me-2 text-primary"></i>
              <strong class="me-auto"></strong><button type="button" class="btn-close" data-bs-dismiss="toast" aria-label="Close"></button></div>
            <div class="toast-body"><p class="mb-2"></p><a class="btn btn-sm btn-primary">Open</a></div>`;
        el.querySelector('strong').textContent = item.title;
        el.querySelector('p').textContent = item.message;
        el.querySelector('a').href = mzUrl(item.url);
        el.querySelector('.btn-close').addEventListener('click', () => el.remove());
        wrap.appendChild(el);
        setTimeout(() => el.remove(), 15000);
    }

    function desktop(item) {
        if (!('Notification' in window) || Notification.permission !== 'granted') return;
        const n = new Notification(item.title, { body: item.message, tag: 'medizon-' + item.id });
        n.onclick = () => { window.focus(); location.href = mzUrl(item.url); };
    }

    const bellMemory = (v) => {     // the app: the newest known count, for a page Back shows again (app-kept.js)
        if (!window.MediZonApp) return null;
        try { if (v === undefined) return sessionStorage.getItem('mzBell'); sessionStorage.setItem('mzBell', v); } catch (e) { /* no storage */ }
        return null;
    };
    function setBadge(id, count) {
        if (id === 'mzBellCount') bellMemory(String(count || 0));
        const el = document.getElementById(id);
        if (!el) return;
        el.textContent = count;
        el.classList.toggle('d-none', !count);
    }
    window.mzSetBadge = setBadge;
    const bell = document.getElementById('mzBellCount');
    if (bell) {
        const old = document.documentElement.dataset.mzBell === 'old' ? bellMemory() : null;
        if (old !== null) setBadge('mzBellCount', Number(old) || 0);
        else bellMemory(bell.classList.contains('d-none') ? '0' : bell.textContent.trim());
    }
    delete document.documentElement.dataset.mzBell;

    // How new alerts reach the page:
    // - One tab per browser holds a live connection (/api/notifications/stream); the server sends "notify" the
    //   moment a notification is created, and that tab tells the other tabs over a BroadcastChannel.
    // - Each tab then fetches anything newer than the last id it has shown (so every tab gets every alert),
    //   and also polls every 30 s as a safety net.
    // - The same connection carries "changed" events, shared with the other tabs the same way (see live pages).
    // - Only the connection-holding tab raises the desktop notification, so there is one popup per alert.
    const store = (key) => ({
        get() { try { return Number(localStorage.getItem(key) || 0); } catch (e) { return 0; } },
        set(v) { try { if (v > this.get()) localStorage.setItem(key, String(v)); } catch (e) { /* private mode */ } },
    });
    const seen = store('mzNotifSeen');        // newest id any tab has shown; stops replays on page loads
    const popped = store('mzNotifPopped');    // newest id that got a desktop popup
    const canElect = 'EventSource' in window && !!navigator.locks;
    let tabSeen = seen.get();
    let leader = false;
    let polling = null;

    async function poll() {
        if (polling) return polling;          // a push and the timer can land together; fetch once
        polling = (async () => {
            try {
                const res = await fetch(mzUrl('/api/notifications/poll?after=' + tabSeen), { credentials: 'same-origin' });
                if (!res.ok || !(res.headers.get('content-type') || '').includes('json')) return;
                const data = await res.json();
                setBadge('mzBellCount', data.unread);
                live.seen(data.version);
                data.items.forEach(item => {
                    if (item.id <= tabSeen) return;
                    toast(item);
                    if ((leader || !canElect) && item.id > popped.get()) { popped.set(item.id); desktop(item); }
                });
                tabSeen = Math.max(tabSeen, data.latest || 0, ...data.items.map(i => i.id));
                seen.set(tabSeen);
            } catch (e) { /* offline: try again next tick */ }
        })().finally(() => { polling = null; });
        return polling;
    }

    const tabs = 'BroadcastChannel' in window ? new BroadcastChannel('mz-notify') : null;

    let events = null, letGo = null;
    function listen() {
        events = new EventSource(mzUrl('/api/notifications/stream'));
        events.addEventListener('notify', () => { poll(); if (tabs) tabs.postMessage('notify'); });
        events.addEventListener('changed', (e) => { live.seen(e.data); if (tabs) tabs.postMessage({ changed: e.data }); });
        events.addEventListener('open', () => poll());       // catch up after a reconnect
    }

    // Logged-in pages carry the bell; only those listen and poll.
    if (document.getElementById('mzBellCount')) {
        // In the app, once the page has settled: it opens a new one for every screen, and those come first
        const inApp = !!window.MediZonApp;
        if (inApp) setTimeout(poll, 1200); else poll();
        setInterval(poll, 30000);
        if (tabs) tabs.onmessage = (e) => (e.data && e.data.changed ? live.seen(e.data.changed) : poll());
        document.addEventListener('visibilitychange', () => { if (!document.hidden) poll(); });
        const connect = () => {
            if (canElect) {
                // Whichever tab gets the lock keeps the connection; when it closes, another tab takes over.
                navigator.locks.request('mz-notify-leader', () => {
                    leader = true;
                    listen();
                    return new Promise((done) => { letGo = done; });
                });
            } else if ('EventSource' in window) {
                listen();
            }
        };
        let starting = setTimeout(connect, inApp ? 1200 : 0);
        // A page with an open connection can't be kept in memory for Back: let go on leaving, connect again on return
        window.addEventListener('pagehide', () => {
            clearTimeout(starting);
            if (events) events.close();
            if (letGo) letGo();
            events = letGo = null;
            leader = false;
        });
        window.addEventListener('pageshow', (e) => { if (e.persisted) { poll(); starting = setTimeout(connect, 300); } });
    }

    // ---- in-page confirm dialog for <form data-mz-confirm="..."> (replaces window.confirm) ----
    let confirmModal, confirmForm;
    function confirmDialog() {
        if (confirmModal) return confirmModal;
        const el = document.createElement('div');
        el.className = 'modal fade';
        el.tabIndex = -1;
        el.setAttribute('aria-labelledby', 'mzConfirmTitle');
        el.setAttribute('aria-hidden', 'true');
        el.innerHTML = `<div class="modal-dialog modal-dialog-centered"><div class="modal-content mz-confirm">
              <div class="modal-body text-center">
                <div class="mz-confirm-icon" aria-hidden="true"><i class="bi bi-exclamation-triangle"></i></div>
                <h2 class="h5 mb-2" id="mzConfirmTitle"></h2>
                <p class="text-muted mb-0" data-mz-msg></p>
              </div>
              <div class="modal-footer justify-content-center border-0 pt-0">
                <button type="button" class="btn btn-outline-secondary" data-bs-dismiss="modal">Keep it</button>
                <button type="button" class="btn btn-danger" data-mz-ok></button>
              </div></div></div>`;
        document.body.appendChild(el);
        el.querySelector('[data-mz-ok]').addEventListener('click', () => {
            const form = confirmForm;
            confirmForm = null;
            bootstrap.Modal.getInstance(el).hide();
            if (form) { form.dataset.mzConfirmed = '1'; form.requestSubmit ? form.requestSubmit() : form.submit(); }
        });
        confirmModal = el;
        return el;
    }

    document.addEventListener('submit', (e) => {
        const form = e.target;
        if (!form.matches('form[data-mz-confirm]')) return;
        if (form.dataset.mzConfirmed) { delete form.dataset.mzConfirmed; return; }
        e.preventDefault();
        const el = confirmDialog();
        el.querySelector('#mzConfirmTitle').textContent = form.dataset.mzConfirmTitle || 'Are you sure?';
        el.querySelector('[data-mz-msg]').textContent = form.dataset.mzConfirm;
        el.querySelector('[data-mz-ok]').textContent = form.dataset.mzConfirmOk || 'Confirm';
        confirmForm = form;
        bootstrap.Modal.getOrCreateInstance(el).show();
    });

    // ---- add to cart: "Add" becomes a - qty + stepper, changed in place through /api/cart ----
    function renderQty(box, qty, message) {
        const max = Number(box.dataset.max || 0);
        box.dataset.qty = qty;
        const add = box.querySelector('.mz-qty-add');
        const stepper = box.querySelector('.mz-qty-stepper');
        const oos = box.querySelector('.mz-qty-oos');
        const note = box.querySelector('.mz-qty-note');
        if (add) add.hidden = qty > 0 || max <= 0;
        if (oos) oos.hidden = qty > 0 || max > 0;
        stepper.hidden = qty <= 0;
        stepper.querySelector('.mz-qty-count').textContent = qty;
        stepper.querySelector('[data-step="1"]').disabled = qty >= max;
        if (note) {
            note.hidden = qty <= 0;
            if (message) note.querySelector('[data-mz-qty-msg]').textContent = message;
        }
    }

    function qtyError(box, text) {
        const el = box.querySelector('.mz-qty-error');
        el.textContent = text;
        el.hidden = false;
        clearTimeout(el._t);
        el._t = setTimeout(() => { el.hidden = true; }, 4000);
    }

    // Cart changes show at once and are saved behind the scenes, one request at a time and in order. More taps on the
    // same medicine while one is being saved become a single request for where they ended up, so none is lost.
    const cartJobs = new Map();         // what to save -> its newest job
    let cartWorking = null;
    function saveCart(key, job) {
        cartJobs.delete(key);
        cartJobs.set(key, job);
        if (!cartWorking) cartWorking = (async () => {
            while (cartJobs.size) {
                const [k, j] = cartJobs.entries().next().value;
                cartJobs.delete(k);
                let data = null, error = '';
                try {
                    const res = await mzFetch(j.path, { method: 'POST', body: JSON.stringify(j.body), keepalive: true });
                    if (res.redirected) { cartJobs.clear(); location.href = res.url; return; }      // signed out: go to the login page
                    data = await res.json();
                    if (!res.ok) error = data.error || 'Could not update your cart.';
                } catch (e) {
                    error = 'Could not reach MediZon. Check your connection.';
                }
                if (error) { cartJobs.delete(k); j.fail(error); }
                else j.done(data, cartJobs.has(k));     // true: a newer change to the same thing is waiting
            }
        })().finally(() => { cartWorking = null; });
    }
    window.mzCartBusy = () => !!cartWorking;
    // Leaving with changes still waiting (the phone's Back): send them on the way out
    window.addEventListener('pagehide', () => {
        const left = [...cartJobs.values()];
        cartJobs.clear();
        left.forEach(j => mzFetch(j.path, { method: 'POST', body: JSON.stringify(j.body), keepalive: true }).catch(() => {}));
    });
    // Opening another page waits for the save (well under a second), so it never shows the cart from before
    document.addEventListener('click', (e) => {
        const a = e.target.closest && e.target.closest('a[href]');
        if (!cartWorking || !a || a.target === '_blank' || a.dataset.bsToggle || e.ctrlKey || e.metaKey || e.shiftKey) return;
        const url = new URL(a.href, location.href);
        if (url.origin !== location.origin || (url.pathname === location.pathname && url.search === location.search)) return;
        e.preventDefault();
        e.stopImmediatePropagation();
        if (window.mzLoader) window.mzLoader.open(url);
        Promise.race([cartWorking, new Promise(ok => setTimeout(ok, 4000))]).then(() => a.click());
    }, true);

    const savedQty = new Map();         // medicine id -> the quantity the server last confirmed
    const cartBoxes = (id) => document.querySelectorAll(`[data-mz-cart="${id}"]`);

    /** Shows {@code qty} of a medicine everywhere on the page. */
    function showQty(id, qty, message) {
        cartBoxes(id).forEach(b => {
            const row = b.closest('[data-mz-cart-row]');
            if (qty === 0 && row) return;       // a cart line at zero goes, it never turns back into an "Add" button
            renderQty(b, qty, message);
            if (!row) return;
            const total = row.querySelector('[data-mz-line-total]');
            if (total && row.dataset.unit) total.textContent = rupees(Number(row.dataset.unit) * qty);
            // All of it for one person: their count follows. Shared between people, the server says who gets the pack.
            const alloc = row.querySelector('[data-mz-alloc]');
            const on = alloc ? [...alloc.querySelectorAll('.mz-alloc-opt.is-on')] : [];
            if (on.length === 1) renderAlloc(alloc, { [on[0].dataset.member]: qty }, qty);
        });
    }

    function setQty(box, qty) {
        const id = box.dataset.mzCart;
        const before = Number(box.dataset.qty || 0);
        const want = Math.max(0, Math.min(qty, Math.max(Number(box.dataset.max || 0), before)));
        if (want === before) return;
        if (!savedQty.has(id)) savedQty.set(id, before);
        const message = want > before ? 'Added to cart' : 'Cart updated';
        showQty(id, want, message);
        refreshCartExtras();
        saveCart(id, {
            path: '/api/cart/' + id, body: { quantity: want },
            done(data, more) {
                savedQty.set(id, data.quantity);
                setBadge('mzCartCount', data.cartCount);
                if (more) return;
                savedQty.delete(id);
                if (data.quantity !== want) showQty(id, data.quantity, message);
                updateCartPage(box, data);
            },
            fail(error) {
                const was = savedQty.get(id) ?? before;
                savedQty.delete(id);
                showQty(id, was);
                refreshCartExtras();
                qtyError(box, error);
            },
        });
    }

    /** The cart page's remove button, or - on the last pack: the line goes at once, the bill follows. */
    function removeLine(row, id) {
        if (row.dataset.mzGoing) return;
        row.dataset.mzGoing = '1';
        const still = document.documentElement.dataset.motion === 'reduce' || matchMedia('(prefers-reduced-motion: reduce)').matches;
        const from = row.nextElementSibling;
        const list = row.parentElement;
        const drop = () => {
            row.remove();
            // The "Items unavailable" heading goes with its last line
            const head = document.querySelector('.mz-cart-group');
            if (head && !document.querySelector('.mz-cart-unavailable')) head.remove();
            refreshCartExtras();
            if (!document.querySelector('[data-mz-cart-row]')) showEmptyCart();
        };
        if (still || !row.animate) drop();
        else {
            const h = row.offsetHeight, gap = parseFloat(getComputedStyle(list).rowGap) || 0;
            row.style.overflow = 'hidden';
            row.style.pointerEvents = 'none';
            row.animate([{ opacity: 1, height: h + 'px', marginBottom: '0px' }, { opacity: 0, height: h + 'px', marginBottom: '0px', offset: .4 },
                { opacity: 0, height: '0px', minHeight: '0px', paddingTop: 0, paddingBottom: 0, borderWidth: 0, marginBottom: -gap + 'px' }],
                { duration: 220, easing: 'ease-out', fill: 'forwards' }).finished.then(drop, drop);
        }
        saveCart(id, {
            path: '/api/cart/' + id, body: { quantity: 0 },
            done(data) {
                savedQty.delete(id);
                setBadge('mzCartCount', data.cartCount);
                const summary = document.querySelector('[data-mz-cart-summary]');
                if (summary) updateCartPage(summary, data);
            },
            fail(error) {
                savedQty.delete(id);
                // Not removed after all: put the line back where it was
                row.getAnimations().forEach(a => a.cancel());
                row.style.overflow = row.style.pointerEvents = '';
                delete row.dataset.mzGoing;
                setTimeout(() => {
                    if (!row.isConnected) list.insertBefore(row, from && from.isConnected ? from : null);
                    showEmptyCart(false);
                    cartBoxes(id).forEach(b => { b.querySelectorAll('.mz-qty-btn[data-step="-1"]').forEach(x => { x.disabled = false; }); });
                    refreshCartExtras();
                    alert(error);
                }, 0);
            },
        });
    }

    /** The cart page with nothing in it, or back to the cart. */
    function showEmptyCart(empty = true) {
        const box = document.querySelector('[data-mz-cart-empty]'), full = document.querySelector('[data-mz-cart-full]');
        if (!box || !full) return;
        box.hidden = !empty;
        full.hidden = empty;
        document.querySelector('[data-mz-cart-count]')?.toggleAttribute('hidden', empty);
        if (empty) window.scrollTo(0, 0);
    }

    /** On the cart page: refresh the row amount and the summary, and drop rows that reach zero. */
    function updateCartPage(box, data) {
        const summary = document.querySelector('[data-mz-cart-summary]');
        if (!summary) return;
        const row = box.closest('[data-mz-cart-row]');
        if (data.empty) return;     // nothing to add up: the last line shows the empty cart as it goes
        // A line that couldn't be delivered, or one that now moves to another store, is simplest shown fresh
        if (row && data.quantity > 0 && (row.classList.contains('mz-cart-unavailable') || !data.store)) { location.reload(); return; }
        const deliveries = summary.querySelector('[data-mz-deliveries]');
        if (deliveries) {
            deliveries.hidden = (data.shipmentCount || 0) < 2;
            deliveries.querySelector('span').textContent = `Comes from ${data.shipmentCount} stores, as separate orders paid for together.`;
        }
        if (row) {
            if (data.quantity > 0) row.querySelector('[data-mz-line-total]').textContent = rupees(data.lineTotal);
            const unit = row.querySelector('[data-mz-unit-price]');
            if (unit && data.unitPrice != null) unit.textContent = rupees(data.unitPrice);
            const store = row.querySelector('[data-mz-line-store]');
            if (store && data.store) store.textContent = data.store;
            const alloc = row.querySelector('[data-mz-alloc]');
            if (alloc && data.allocation) renderAlloc(alloc, data.allocation, data.quantity);
        }
        const freeDelivery = Number(data.deliveryFee) === 0;
        summary.querySelector('[data-mz-subtotal]').textContent = rupees(data.subtotal);
        summary.querySelector('[data-mz-delivery]').textContent = freeDelivery ? 'Free' : rupees(data.deliveryFee);
        const roundOff = summary.querySelector('[data-mz-round-off]');
        if (roundOff) {
            const r = Number(data.roundOff);
            roundOff.hidden = r === 0;
            roundOff.querySelector('[data-mz-round-off-value]').textContent = (r < 0 ? '−' : '+') + rupees(Math.abs(r));
        }
        summary.querySelector('[data-mz-total]').textContent = rupees(data.total);
        summary.querySelector('[data-mz-free-note]').hidden = freeDelivery;
        summary.querySelector('[data-mz-rx-note]').hidden = !data.prescriptionRequired;
        updateMinOrder(summary, data);
        if (row && data.unitPrice != null) row.dataset.unit = data.unitPrice;
        refreshCartExtras();
    }

    /**
     * Cart page: the item count, each line's struck MRP, the "You save ... on MRP" strip (ticked lines only) and the
     * ticks: unticked cards dimmed, and "Checkout 2 items" for however many are ticked.
     */
    function refreshCartExtras() {
        const rows = document.querySelectorAll('[data-mz-cart-row]');
        if (!rows.length) return;
        const ticks = document.querySelectorAll('[data-mz-select]');
        // Lines that can't be ordered right now have no tick and stay in the cart: checkout takes the rest
        const ticked = [...ticks].filter(t => t.checked && !t.closest('.mz-cart-unavailable')).length;
        rows.forEach(row => {
            const tick = row.querySelector('[data-mz-select]');
            row.classList.toggle('is-unticked', !!tick && !tick.checked);
        });
        if (ticks.length) {
            const none = document.querySelector('[data-mz-none-selected]');
            if (none) none.hidden = ticked > 0 || !document.querySelector('[data-mz-cart-row]:not(.mz-cart-unavailable)');
            const n = document.querySelector('[data-mz-checkout-count]');
            if (n) n.textContent = `${ticked} ${ticked === 1 ? 'item' : 'items'}`;   // "Checkout 2 items"
        }
        let saved = 0;
        rows.forEach(row => {
            if (row.classList.contains('is-unticked')) return;
            const mrp = Number(row.dataset.mrp || 0), unit = Number(row.dataset.unit || 0);
            const off = mrp > unit ? Math.round((mrp - unit) * 100 / mrp) : 0;
            const struck = row.querySelector('[data-mz-mrp]');
            if (struck) struck.hidden = off <= 0;
            const qty = Number(row.querySelector('[data-mz-cart]')?.dataset.qty || 0);
            if (off > 0 && !row.classList.contains('mz-cart-unavailable')) saved += (mrp - unit) * qty;
        });
        fitCartAmounts();
        const count = document.querySelector('[data-mz-cart-count]');
        if (count) count.textContent = rows.length + (rows.length === 1 ? ' item' : ' items');
        const save = document.querySelector('[data-mz-savings]');
        if (save) {
            save.hidden = saved < 0.005;
            save.querySelector('[data-mz-savings-text]').textContent = `You save ${rupees(saved)} on MRP with this order`;
        }
    }
    /** Cart cards: a long line amount steps its font down so it stays on the stepper's line (never wraps). */
    function fitCartAmounts() {
        document.querySelectorAll('[data-mz-line-total]').forEach(el => {
            el.style.fontSize = '';
            let size = parseFloat(getComputedStyle(el).fontSize);
            const min = size * 0.65;
            while (el.scrollWidth > el.clientWidth + 0.5 && size > min) {
                size -= 0.5;
                el.style.fontSize = size + 'px';
            }
        });
    }
    let fitTimer;
    window.addEventListener('resize', () => { clearTimeout(fitTimer); fitTimer = setTimeout(fitCartAmounts, 100); });
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(fitCartAmounts);
    refreshCartExtras();

    // ---- Cart: tick lines for checkout (partial checkout); the totals count ticked lines only ----
    document.addEventListener('change', (e) => {
        const one = e.target.closest('[data-mz-select]');
        const summary = document.querySelector('[data-mz-cart-summary]');
        if (!one || !summary) return;
        const want = one.checked;
        refreshCartExtras();
        saveCart('tick ' + one.dataset.mzSelect, {
            path: '/api/cart/' + one.dataset.mzSelect + '/selected', body: { selected: want },
            done(data, more) { if (!more) updateCartPage(summary, data); },     // no row: just the bill, minimum order and checkout button
            fail() {
                one.checked = !want;            // put it back
                refreshCartExtras();
                alert('Could not update your selection. Check your connection and try again.');   // the app shows it as a pop-up
            },
        });
    });

    /** Below the admin's minimum order value: how much more to add, and checkout waits until it's reached. */
    function updateMinOrder(summary, data) {
        const box = summary.querySelector('[data-mz-min-order]');
        if (!box || data.minOrderShort == null) return;
        const short = Number(data.minOrderShort), min = Number(data.minOrderValue);
        // Nothing that can be ordered is ticked: no "add ₹X more", just "select items" (refreshCartExtras) and checkout
        // waits. Lines that can't be ordered right now stay in the cart and don't hold checkout up.
        const none = (data.checkoutCount ?? data.selectedCount) === 0;
        box.hidden = short <= 0 || none;
        box.querySelector('[data-mz-min-order-text]').textContent = `Add ${rupees(short)} more to place your order`;
        const bar = box.querySelector('[data-mz-min-order-bar]');
        if (bar) bar.style.width = (min > 0 ? Math.min(100, Math.floor(Number(data.subtotal) * 100 / min)) : 100) + '%';
        const link = summary.querySelector('[data-mz-checkout-link]');
        if (link) {
            link.classList.toggle('disabled', short > 0 || none);
            link.setAttribute('aria-disabled', String(short > 0 || none));
        }
    }

    /** An amount from the API (a number of rupees) the way the pages print it: ₹1,234.50. */
    function rupees(amount) {
        return '₹' + Number(amount).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
    }

    document.addEventListener('submit', (e) => {
        if (e.target.matches('[data-mz-cart-remove]')) {
            e.preventDefault();
            removeLine(e.target.closest('[data-mz-cart-row]'), e.target.dataset.mzCartRemove);
            return;
        }
        const box = e.target.closest('[data-mz-cart]');
        if (!box || !e.target.matches('.mz-qty-add')) return;
        e.preventDefault();
        setQty(box, 1);
    });
    document.addEventListener('click', (e) => {
        const btn = e.target.closest('.mz-qty-btn');
        if (!btn) return;
        const box = btn.closest('[data-mz-cart]');
        const qty = Number(box.dataset.qty || 0) + Number(btn.dataset.step);
        // On the cart page, going below 1 is the same as the row's remove button
        const remove = qty <= 0 && box.closest('[data-mz-cart-row]')?.querySelector('.mz-cart-remove form');
        if (remove) { btn.disabled = true; remove.requestSubmit(); return; }
        setQty(box, qty);
    });

    // ---- AI prescription reading takes a few seconds: say so on the button ----
    document.addEventListener('submit', (e) => {
        if (!e.target.matches('[data-mz-ai-busy]') || e.defaultPrevented) return;
        const btn = e.target.querySelector('button[type="submit"]');
        if (!btn) return;
        setTimeout(() => {      // after the form has submitted, so the button's value still goes with it
            btn.disabled = true;
            btn.innerHTML = '<span class="spinner-border spinner-border-sm me-2" aria-hidden="true"></span>';
            btn.append(btn.dataset.busyText || 'Reading your prescription…');
        }, 0);
    });

    // ---- pharmacist's approval form: add or remove medicine rows ----
    document.addEventListener('click', (e) => {
        const add = e.target.closest('[data-mz-cover-add]');
        if (add) {
            const box = add.closest('[data-mz-cover]');
            const row = box.querySelector('[data-mz-cover-blank]').cloneNode(true);
            row.removeAttribute('data-mz-cover-blank');
            row.querySelector('select').value = '';
            row.querySelector('input').value = '1';
            add.before(row);
            row.querySelector('select').focus();
            return;
        }
        const remove = e.target.closest('[data-mz-cover-remove]');
        if (remove) {
            const row = remove.closest('.mz-cover-row');
            if (row.hasAttribute('data-mz-cover-blank')) { row.querySelector('select').value = ''; return; }
            row.remove();
        }
    });

    // ---- "Reading your prescription": the page fades behind a spinner while the AI reads it (5-15 s) ----
    // Shown for prescription uploads and "Read the medicines on it"; other uploads keep just their button's spinner.
    const reading = (() => {
        let box = null;
        const show = (count) => {
            if (!box) {
                box = document.createElement('div');
                box.className = 'mz-reading';
                box.setAttribute('role', 'status');
                box.setAttribute('aria-live', 'polite');
                box.innerHTML = '<div class="mz-reading-spinner" aria-hidden="true"><i class="bi bi-file-earmark-medical"></i></div>'
                    + '<div class="mz-reading-title"></div><div class="mz-reading-hint"></div>';
                document.body.appendChild(box);
            }
            const many = count > 1;
            box.querySelector('.mz-reading-title').textContent =
                many ? `Reading ${count} prescriptions…` : 'Reading your prescription…';
            box.querySelector('.mz-reading-hint').textContent =
                many ? 'A few are read at a time. This can take up to a minute.' : 'This usually takes 5–15 seconds.';
            box.classList.add('show');
        };
        // Back on this page (kept in memory): hide it
        window.addEventListener('pageshow', () => box?.classList.remove('show'));
        return { show };
    })();
    const filesIn = (form) => [...form.querySelectorAll('input[type="file"]')].reduce((n, i) => n + i.files.length, 0);

    // "Upload prescription" in the header / category bar: pick a file and it uploads and is read straight away
    document.addEventListener('change', (e) => {
        if (!e.target.matches('[data-mz-rx-quick] input[type="file"]') || !e.target.files.length) return;
        const form = e.target.form;
        reading.show(e.target.files.length);
        form.submit();      // submit() fires no submit event, so the screen is shown here
    });

    // Prescriptions page, checkout, "Read the medicines on it": the same screen once the form really goes
    document.addEventListener('submit', (e) => {
        const form = e.target;
        if (!form.matches || !form.matches('[data-mz-ai-busy]')) return;
        setTimeout(() => { if (!e.defaultPrevented) reading.show(filesIn(form) || 1); }, 0);
    });

    // ---- "Notify me" on out-of-stock products: a back-in-stock alert, on or off through /api/stock-alerts ----
    document.addEventListener('submit', async (e) => {
        const box = e.target.closest('[data-mz-notify]');
        if (!box) return;
        e.preventDefault();
        if (box.classList.contains('is-busy')) return;
        const on = box.dataset.on !== 'true';
        box.classList.add('is-busy');
        try {
            const res = await mzFetch('/api/stock-alerts/' + box.dataset.mzNotify, { method: 'POST', body: JSON.stringify({ on }) });
            if (res.redirected) { location.href = res.url; return; }
            const data = await res.json();
            const cart = box.closest('[data-mz-cart]');
            if (!res.ok) { if (cart) qtyError(cart, data.error || 'Could not set the alert.'); return; }
            document.querySelectorAll(`[data-mz-notify="${box.dataset.mzNotify}"]`).forEach(b => {
                b.dataset.on = String(data.on);
                const btn = b.querySelector('button');
                btn.setAttribute('aria-pressed', String(data.on));
                btn.title = data.on ? 'Tap to stop the back-in-stock alert' : "Get notified when it's back in stock";
                const input = b.querySelector('input[name="on"]');
                if (input) input.value = String(!data.on);
            });
        } catch (err) {
            const cart = box.closest('[data-mz-cart]');
            if (cart) qtyError(cart, 'Could not reach MediZon. Check your connection.');
        } finally {
            box.classList.remove('is-busy');
        }
    });

    // The assistant can change the cart too; resync every stepper on the page when it does.
    document.addEventListener('mz:cart-changed', async () => {
        if (!document.querySelector('[data-mz-cart], #mzCartCount')) return;
        try {
            const res = await fetch(mzUrl('/api/cart'), { credentials: 'same-origin' });
            if (!res.ok) return;
            const data = await res.json();
            if (cartWorking) return;        // changed again meanwhile: what's on screen is newer
            document.querySelectorAll('[data-mz-cart]').forEach(b => renderQty(b, data.quantities[b.dataset.mzCart] || 0));
            setBadge('mzCartCount', data.cartCount);
        } catch (e) { /* the next page load will show the right numbers */ }
    });

    // ---- admin product image: Upload or Link, with a live preview ----
    document.querySelectorAll('[data-mz-image-picker]').forEach(box => {
        const img = box.querySelector('[data-mz-image-preview]');
        const icon = box.querySelector('[data-mz-image-placeholder]');
        const file = box.querySelector('input[name="imageFile"]');
        const link = box.querySelector('input[name="imageLink"]');
        const remove = box.querySelector('input[name="removeImage"]');
        const original = img.getAttribute('src') || '';
        let objectUrl;
        const show = (src) => {
            img.classList.toggle('d-none', !src);
            icon.classList.toggle('d-none', !!src);
            if (src) img.src = src; else img.removeAttribute('src');
        };
        const current = () => (remove && remove.checked) ? '' : original;
        img.addEventListener('error', () => show(''));

        file.addEventListener('change', () => {
            if (objectUrl) URL.revokeObjectURL(objectUrl);
            objectUrl = file.files[0] ? URL.createObjectURL(file.files[0]) : null;
            if (objectUrl) { link.value = ''; if (remove) remove.checked = false; }
            show(objectUrl || current());
        });
        link.addEventListener('input', () => {
            const v = link.value.trim();
            if (v) { file.value = ''; if (remove) remove.checked = false; }
            show(/^https?:\/\//i.test(v) ? v : current());
        });
        if (remove) remove.addEventListener('change', () => {
            if (remove.checked) { file.value = ''; link.value = ''; }
            show(current());
        });
    });

    // ---- cart: who the packs are for ----
    // One pack goes to one choice (tapping another moves it). With several packs, each chosen person has their own
    // - n + and the line's quantity is their sum. "Others" (outside the family) is never mixed with family members.
    function renderAlloc(box, allocation, quantity) {
        const max = Number(box.dataset.max || 0);
        const opts = [...box.querySelectorAll('.mz-alloc-opt')];
        const on = opts.filter(o => (allocation[o.dataset.member] || 0) > 0).length;
        box.classList.toggle('is-multi', quantity > 1);
        opts.forEach(o => {
            const n = allocation[o.dataset.member] || 0;
            o.dataset.packs = n;
            o.classList.toggle('is-on', n > 0);
            o.querySelector('.mz-alloc-pick').setAttribute('aria-pressed', n > 0);
            o.querySelector('.mz-alloc-n').textContent = n;
            o.querySelector('[data-d="1"]').disabled = quantity >= max;
            o.querySelector('[data-d="-1"]').disabled = on === 1 && n <= 1;   // the last pack goes with the main stepper
        });
        const patients = box.querySelector('[data-mz-patients]');
        if (patients) {
            const names = [...new Set(opts.filter(o => (allocation[o.dataset.member] || 0) > 0)
                .map(o => o.dataset.patient).filter(Boolean))];
            patients.querySelector('span').textContent = names.join(', ');
            patients.hidden = names.length === 0;
        }
    }
    document.querySelectorAll('[data-mz-alloc]').forEach(box => {
        const now = {};
        box.querySelectorAll('.mz-alloc-opt').forEach(o => { now[o.dataset.member] = Number(o.dataset.packs || 0); });
        renderAlloc(box, now, Object.values(now).reduce((a, b) => a + b, 0));
    });

    function allocError(box, text) {
        const err = box.querySelector('.mz-qty-error');
        err.textContent = text;
        err.hidden = false;
        clearTimeout(err._t);
        err._t = setTimeout(() => { err.hidden = true; }, 5000);
    }

    /** The packs per person after a tap, or null when the tap changes nothing. */
    function nextAllocation(box, opt, step) {
        const max = Number(box.dataset.max || 0);
        const opts = [...box.querySelectorAll('.mz-alloc-opt')];
        const next = {};
        opts.forEach(o => { next[o.dataset.member] = Number(o.dataset.packs || 0); });
        const total = Object.values(next).reduce((a, b) => a + b, 0);
        const on = opts.filter(o => next[o.dataset.member] > 0);
        const id = opt.dataset.member;
        const mine = next[id];

        if (step) {                                              // - n + on one person
            if (step > 0 && total >= max) { allocError(box, `Only ${max} packs are in stock.`); return null; }
            if (step < 0 && mine <= 1 && on.length === 1) return null;
            next[id] = Math.max(0, mine + step);
            return next;
        }
        if (mine > 0) {                                          // tapping someone already chosen
            if (on.length === 1) return null;                    // someone has to get it
            next[id] = 0;                                        // their packs come off the line
            return next;
        }
        if (total <= 1) {                                        // one pack: it goes to them
            Object.keys(next).forEach(k => { next[k] = 0; });
            next[id] = 1;
            return next;
        }
        const biggest = on.reduce((a, b) => (next[b.dataset.member] > next[a.dataset.member] ? b : a));
        if (next[biggest.dataset.member] >= 2) {                 // share an existing pack with them
            next[biggest.dataset.member] -= 1;
            next[id] = 1;
            return next;
        }
        if (total >= max) { allocError(box, `Only ${max} packs are in stock.`); return null; }
        next[id] = 1;                                            // everyone has one already: add a pack for them
        return next;
    }

    document.addEventListener('click', async (e) => {
        const pick = e.target.closest('.mz-alloc-pick');
        const stepBtn = e.target.closest('.mz-alloc-step button');
        if (!pick && !stepBtn) return;
        const box = e.target.closest('[data-mz-alloc]');
        const opt = e.target.closest('.mz-alloc-opt');
        if (!box) return;
        const id = box.dataset.mzAlloc;
        const packsNow = () => Object.fromEntries([...box.querySelectorAll('.mz-alloc-opt')].map(o => [o.dataset.member, Number(o.dataset.packs || 0)]));
        const sum = (p) => Object.values(p).reduce((a, b) => a + b, 0);
        const main = box.closest('[data-mz-cart-row]')?.querySelector('[data-mz-cart]');
        // A pack just added is still being given to someone: decide from the settled split
        if (cartWorking && main && Number(main.dataset.qty) !== sum(packsNow())) await cartWorking;
        const was = packsNow();
        const packs = nextAllocation(box, opt, stepBtn ? Number(stepBtn.dataset.d) : 0);
        if (!packs) return;
        renderAlloc(box, packs, sum(packs));
        cartBoxes(id).forEach(b => renderQty(b, sum(packs), 'Cart updated'));
        const row = box.closest('[data-mz-cart-row]');
        const total = row?.querySelector('[data-mz-line-total]');
        if (total && row.dataset.unit) total.textContent = rupees(Number(row.dataset.unit) * sum(packs));
        box.querySelector('.mz-qty-error').hidden = true;
        saveCart(id, {
            path: '/api/cart/' + id + '/allocation', body: { packs },
            done(data, more) {
                setBadge('mzCartCount', data.cartCount);
                if (more) return;
                cartBoxes(id).forEach(b => renderQty(b, data.quantity, 'Cart updated'));
                updateCartPage(box, data);
            },
            fail(error) {
                renderAlloc(box, was, sum(was));
                cartBoxes(id).forEach(b => renderQty(b, sum(was)));
                if (total && row.dataset.unit) total.textContent = rupees(Number(row.dataset.unit) * sum(was));
                allocError(box, error);
            },
        });
    });

    // ---- plan form: show the fields for the chosen schedule; custom dates as removable chips ----
    document.querySelectorAll('[data-mz-schedule]').forEach(section => {
        const radios = section.querySelectorAll('[data-mz-schedule-type]');
        const sync = () => {
            const type = [...radios].find(r => r.checked)?.value || 'EVERY_DAY';
            section.querySelectorAll('[data-show-for]').forEach(el => {
                el.hidden = !el.dataset.showFor.split(' ').includes(type);
            });
        };
        radios.forEach(r => r.addEventListener('change', sync));
        sync();

        // The common shelf only tracks stock: no schedule or refills. For a person, offer to move stock off the shelf.
        const member = document.querySelector('[data-mz-plan-member]');
        const medicine = document.querySelector('[data-mz-plan-medicine]');
        const take = document.querySelector('[data-mz-take-common]');
        // Medicines on offer depend on who takes them: each option lists the member ids it was delivered for.
        // Options are rebuilt rather than hidden, since Safari ignores hidden <option>s.
        // "Other" (type the name) is always offered, last
        const otherOption = medicine ? medicine.querySelector('option[data-other]') : null;
        const allMedicines = medicine ? [...medicine.options].filter(o => o.value && !o.dataset.other) : [];
        const syncMedicines = () => {
            if (!medicine || !member) return;
            const who = member.value;
            const chosen = medicine.value;
            const fits = allMedicines.filter(o => (o.dataset.members || '').split(' ').includes(who));
            [...medicine.options].forEach(o => { if (o.value && !o.dataset.other) o.remove(); });
            fits.forEach(o => medicine.add(o, otherOption));
            medicine.value = fits.some(o => o.value === chosen) || (otherOption && chosen === otherOption.value) ? chosen : '';
            document.querySelector('[data-mz-plan-medicine-none]').hidden = fits.length > 0;
            document.querySelector('[data-mz-plan-medicine-hint]').hidden = fits.length === 0;
        };
        if (member) {
            member.addEventListener('change', syncMedicines);
            syncMedicines();
            const syncMember = () => {
                const shelf = member.selectedOptions[0]?.dataset.common === 'true';
                const other = !!medicine?.selectedOptions[0]?.dataset.other;
                document.querySelectorAll('[data-mz-person-only]').forEach(el => { el.hidden = shelf; });
                document.querySelectorAll('[data-mz-shelf-only]').forEach(el => { el.hidden = !shelf; });
                // A typed-in medicine isn't sold here: no ordering (a low-supply alert only), nothing to move from the shelf
                document.querySelectorAll('[data-mz-catalog-only]').forEach(el => { el.hidden = other; });
                document.querySelectorAll('[data-mz-other-only]').forEach(el => { el.hidden = !other; });
                if (other) {
                    const auto = document.querySelector('[data-mz-reorder-mode][value="AUTO"]');
                    const manual = document.querySelector('[data-mz-reorder-mode][value="MANUAL"]');
                    if (auto && auto.checked && manual) { manual.checked = true; manual.dispatchEvent(new Event('change', { bubbles: true })); }
                }
                if (take && medicine) {
                    const opt = medicine.selectedOptions[0];
                    const units = Number(opt?.dataset.shelf || 0);
                    take.hidden = shelf || other || units <= 0;
                    take.querySelector('[data-mz-take-common-text]').textContent = units > 0
                        ? `${units} ${opt.dataset.unit} on the common shelf. We'll move what this course needs, or all of it for an ongoing medicine.`
                        : '';
                }
            };
            member.addEventListener('change', syncMember);
            if (medicine) medicine.addEventListener('change', syncMember);
            syncMember();
        }

        // Automatic refills: choose which saved address they go to
        const refillAddress = document.querySelector('[data-mz-refill-address]');
        if (refillAddress) {
            const modes = document.querySelectorAll('[data-mz-reorder-mode]');
            const syncRefill = () => {
                refillAddress.hidden = [...modes].find(r => r.checked)?.value !== 'AUTO';
            };
            modes.forEach(r => r.addEventListener('change', syncRefill));
            syncRefill();
        }

        const dates = section.querySelector('[data-mz-dates]');
        if (!dates) return;
        const input = dates.querySelector('[data-mz-date-input]');
        const add = dates.querySelector('[data-mz-date-add]');
        const list = dates.querySelector('[data-mz-date-list]');
        input.removeAttribute('name');            // with JavaScript, the chips carry the dates
        add.hidden = false;
        const fmt = new Intl.DateTimeFormat('en-IN', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
        const addDate = () => {
            const v = input.value;
            if (!v) { input.focus(); return; }
            if (list.querySelector(`input[value="${v}"]`)) { input.value = ''; return; }
            const li = document.createElement('li');
            li.innerHTML = '<input type="hidden" name="customDates"><span></span>'
                + '<button type="button" class="btn-close btn-close-sm" aria-label="Remove date" data-mz-date-remove></button>';
            li.querySelector('input').value = v;
            li.querySelector('span').textContent = fmt.format(new Date(v + 'T00:00:00'));
            const after = [...list.children].find(c => c.querySelector('input').value > v);
            list.insertBefore(li, after || null);
            input.value = '';
            input.focus();
        };
        add.addEventListener('click', addDate);
        input.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); addDate(); } });
        list.addEventListener('click', (e) => {
            if (e.target.matches('[data-mz-date-remove]')) e.target.closest('li').remove();
        });
    });

    // ---- alerts on this device: member picks only matter for "Only these members" ----
    document.querySelectorAll('[data-mz-device-form]').forEach(form => {
        const picks = form.querySelector('[data-mz-member-picks]');
        const sync = () => {
            const all = form.querySelector('[data-mz-all]:checked')?.value !== 'false';
            picks.classList.toggle('is-off', all);
            picks.querySelectorAll('input').forEach(i => { i.disabled = all; });
        };
        form.querySelectorAll('[data-mz-all]').forEach(r => r.addEventListener('change', sync));
        sync();
    });

    // ---- return request: photo previews and the photo limit ----
    document.querySelectorAll('[data-mz-return-photos]').forEach(input => {
        const box = document.querySelector('[data-mz-photo-previews]');
        const err = document.querySelector('[data-mz-photo-error]');
        const max = Number(input.dataset.max || 3);
        let urls = [];
        input.addEventListener('change', () => {
            urls.forEach(u => URL.revokeObjectURL(u));
            box.replaceChildren();
            err.hidden = input.files.length <= max;
            if (input.files.length > max) {
                err.textContent = `Choose at most ${max} photos.`;
                input.value = '';
                urls = [];
                return;
            }
            urls = [...input.files].map(f => URL.createObjectURL(f));
            urls.forEach((u, i) => {
                const img = document.createElement('img');
                img.src = u;
                img.alt = 'Photo ' + (i + 1);
                box.appendChild(img);
            });
        });
    });

    // ---- admin promo form: ₹ or % on the discount, and the cap only for percent promos ----
    document.querySelectorAll('[data-mz-promo-form]').forEach(form => {
        const sync = () => {
            const pct = form.querySelector('[data-mz-promo-kind]:checked')?.value !== 'FLAT';
            form.querySelector('[data-mz-promo-unit-pre]').hidden = pct;
            form.querySelector('[data-mz-promo-unit-post]').hidden = !pct;
            const cap = form.querySelector('[data-mz-promo-cap]');
            cap.hidden = !pct;
            cap.querySelector('input').disabled = !pct;
            form.querySelector('#amount').max = pct ? '100' : '';
        };
        form.querySelectorAll('[data-mz-promo-kind]').forEach(r => r.addEventListener('change', sync));
        sync();
    });

    // ---- return request: step 1 (items, reason, photos) then step 2 (pickup address, date, refund) ----
    document.querySelectorAll('[data-mz-return-form]').forEach(form => {
        const step1 = form.querySelector('[data-mz-return-step="1"]');
        const step2 = form.querySelector('[data-mz-return-step="2"]');
        const mark2 = form.querySelector('[data-mz-step-mark="2"]');
        const stepErr = form.querySelector('[data-mz-step-error]');
        const submitErr = form.querySelector('[data-mz-submit-error]');
        const qtys = [...form.querySelectorAll('input[name=qty]')];
        const photos = form.querySelector('[data-mz-return-photos]');
        const noun = form.dataset.mzKind || 'return';   // "return" or "exchange"
        let onStep2 = false;

        form.querySelector('[data-mz-return-steps]').hidden = false;
        form.querySelector('[data-mz-step-nav]').hidden = false;
        form.querySelector('[data-mz-step-back]').hidden = false;
        form.querySelector('[data-mz-step-cancel]').hidden = true;

        const show = (two) => {
            onStep2 = two;
            step1.hidden = two;
            step2.hidden = !two;
            mark2.classList.toggle('done', two);
            form.closest('main').scrollIntoView({ behavior: 'smooth', block: 'start' });
        };
        const fail = (box, msg) => { box.textContent = msg; box.hidden = false; return false; };

        // The same checks the server makes, so a mistake doesn't send the customer back to an empty form
        const step1Ok = () => {
            stepErr.hidden = true;
            if (qtys.some(q => Number(q.value) < 0 || Number(q.value) > Number(q.max) || !Number.isInteger(Number(q.value)))) {
                return fail(stepErr, `Check the number of packs: you can ${noun} up to the amount shown for each medicine.`);
            }
            if (!qtys.some(q => Number(q.value) > 0)) return fail(stepErr, `Choose the packs you want to ${noun}.`);
            const reason = form.querySelector('input[name=reason]:checked');
            if (!reason) return fail(stepErr, `Choose a reason for the ${noun}.`);
            if (reason.value === 'OTHER' && !form.querySelector('[name=details]').value.trim()) return fail(stepErr, "Tell us what's wrong.");
            if (!photos.files.length) return fail(stepErr, 'Add at least one photo of the medicine and its packaging.');
            return true;
        };

        // Refund total follows the packs chosen in step 1
        const total = form.querySelector('[data-mz-refund-total]');
        const syncTotal = () => {
            if (!total) return;   // an exchange has no refund
            // What was paid per pack, after any promo (the server rounds the same way: down to the paisa)
            const sum = qtys.reduce((s, q) => {
                const n = Math.max(0, Number(q.value) || 0), of = Number(q.dataset.of || 1), net = Number(q.dataset.net || 0);
                return s + (n >= of ? net : Math.floor(net * n / of * 100) / 100);
            }, 0);
            total.textContent = '₹' + sum.toFixed(2);
        };
        qtys.forEach(q => q.addEventListener('input', syncTotal));

        // Inputs of an unchosen option are switched off, so they're neither checked nor sent
        const toggle = (box, on) => {
            box.hidden = !on;
            box.querySelectorAll('input, select').forEach(i => { i.disabled = !on; });
        };
        const newBox = form.querySelector('[data-mz-pickup-new]');
        const syncPickup = () => toggle(newBox, form.querySelector('[data-mz-pickup-from]:checked')?.value === 'new');
        form.querySelectorAll('[data-mz-pickup-from]').forEach(r => r.addEventListener('change', syncPickup));
        const refundBoxes = [...form.querySelectorAll('[data-mz-refund-for]')];
        const syncRefund = () => {
            const mode = form.querySelector('[data-mz-refund-mode]:checked')?.value;
            refundBoxes.forEach(b => toggle(b, b.dataset.mzRefundFor === mode));
        };
        form.querySelectorAll('[data-mz-refund-mode]').forEach(r => r.addEventListener('change', syncRefund));

        // A typed PIN code is checked against the areas we serve
        const pin = form.querySelector('[data-mz-pickup-pin]');
        const pinStatus = form.querySelector('[data-mz-pickup-pin-status]');
        let pinOk = null, pinTimer;
        pin.addEventListener('input', () => {
            clearTimeout(pinTimer);
            pinOk = null;
            pinStatus.textContent = '';
            const p = pin.value.replace(/\s+/g, '');
            if (!/^[1-9][0-9]{5}$/.test(p)) return;
            pinTimer = setTimeout(async () => {
                try {
                    const res = await mzFetch('/api/location/check?pincode=' + p);
                    const data = await res.json();
                    if (pin.value.replace(/\s+/g, '') !== p) return;   // typed on meanwhile
                    pinOk = !!data.serviceable;
                    pinStatus.className = 'small mt-1 ' + (pinOk ? 'text-success' : 'text-danger');
                    pinStatus.textContent = pinOk ? `We pick up from ${p}` : `We don't pick up from ${p} yet`;
                } catch (e) { pinOk = null; }
            }, 300);
        });

        const step2Ok = () => {
            submitErr.hidden = true;
            const from = form.querySelector('[data-mz-pickup-from]:checked');
            if (!from) return fail(submitErr, 'Choose where we should pick the packs up from.');
            if (from.value === 'new') {
                const bad = [...newBox.querySelectorAll('input[required]')].find(i => !i.checkValidity());
                if (bad) {
                    bad.focus();
                    return fail(submitErr, 'Fill in the pickup address: ' + form.querySelector(`label[for="${bad.id}"]`).textContent.trim().toLowerCase() + '.');
                }
                if (pinOk === false) return fail(submitErr, "We don't pick up from that PIN code yet. Choose another address.");
            }
            const modes = form.querySelectorAll('[data-mz-refund-mode]');
            if (modes.length) {
                const mode = form.querySelector('[data-mz-refund-mode]:checked');
                if (!mode) return fail(submitErr, 'Choose where the refund should go.');
                const box = form.querySelector(`[data-mz-refund-for="${mode.value}"]`);
                const bad = box && [...box.querySelectorAll('input[required]')].find(i => !i.checkValidity());
                if (bad) {
                    bad.focus();
                    return fail(submitErr, 'Check the ' + form.querySelector(`label[for="${bad.id}"]`).textContent.trim().toLowerCase() + '.');
                }
                const same = box && box.querySelector('[data-mz-same-as]');
                if (same && same.value.trim() !== form.querySelector('#' + same.dataset.mzSameAs).value.trim()) {
                    same.focus();
                    return fail(submitErr, "The account numbers don't match.");
                }
            }
            return true;
        };

        form.querySelector('[data-mz-step-next]').addEventListener('click', () => { if (step1Ok()) show(true); });
        form.querySelector('[data-mz-step-back]').addEventListener('click', () => show(false));
        form.addEventListener('submit', (e) => {
            if (!onStep2) {   // Enter pressed in step 1
                e.preventDefault();
                if (step1Ok()) show(true);
            } else if (!step2Ok()) {
                e.preventDefault();
            }
        });

        syncTotal();
        syncPickup();
        syncRefund();
        step2.hidden = true;
    });

    // ---- support ticket: notice a reply while the page is open. Shows it right away, unless a reply is being typed ----
    (function () {
        const page = document.querySelector('[data-mz-ticket-poll]');
        if (!page) return;
        const latest = Number(page.dataset.latest || 0);
        const banner = document.querySelector('[data-mz-ticket-new]');
        const typing = () => [...document.querySelectorAll('[data-mz-reply] textarea')].some(t => t.value.trim())
            || [...document.querySelectorAll('[data-mz-reply] input[type=file]')].some(f => f.files.length);
        const showLatest = () => { location.hash = 'latest'; location.reload(); };
        const timer = setInterval(async () => {
            if (document.hidden) return;
            try {
                const res = await fetch(page.dataset.mzTicketPoll, { credentials: 'same-origin', headers: { Accept: 'application/json' } });
                if (!res.ok || !(res.headers.get('content-type') || '').includes('json')) return;   // signed out, or offline
                const data = await res.json();
                if (Number(data.latest) <= latest) return;
                clearInterval(timer);
                if (typing()) banner.hidden = false; else showLatest();
            } catch (e) { /* try again next time */ }
        }, 15000);
        document.querySelector('[data-mz-ticket-refresh]')?.addEventListener('click', (e) => { e.preventDefault(); showLatest(); });
    })();

    // ---- admin sales report: show the inputs for the chosen period type; financial years read best month by month ----
    document.querySelectorAll('[data-mz-period-form]').forEach(form => {
        const sync = (changed) => {
            const kind = form.querySelector('[data-mz-period]:checked')?.value || 'range';
            form.querySelectorAll('[data-period-for]').forEach(el => { el.hidden = el.dataset.periodFor !== kind; });
            if (changed && kind === 'fy') form.querySelector('#gMonth').checked = true;
        };
        form.querySelectorAll('[data-mz-period]').forEach(r => r.addEventListener('change', () => sync(true)));
        sync(false);
    });

    // "Turn on desktop alerts" buttons
    document.querySelectorAll('[data-mz-enable-alerts]').forEach(btn => {
        const sync = () => {
            if (!('Notification' in window)) { btn.textContent = 'Desktop alerts not supported'; btn.disabled = true; return; }
            if (Notification.permission === 'granted') { btn.innerHTML = '<i class="bi bi-bell-fill me-1"></i>Desktop alerts on'; btn.disabled = true; }
            if (Notification.permission === 'denied') { btn.textContent = 'Alerts blocked in browser settings'; btn.disabled = true; }
        };
        sync();
        btn.addEventListener('click', async () => { await Notification.requestPermission(); sync(); });
    });

    // ---- account settings: show / hide passwords, and catch mismatched new passwords before posting ----
    document.addEventListener('click', (e) => {
        const btn = e.target.closest('[data-mz-pw-toggle]');
        if (!btn) return;
        const input = btn.parentElement.querySelector('input');
        const show = input.type === 'password';
        input.type = show ? 'text' : 'password';
        btn.setAttribute('aria-label', show ? 'Hide password' : 'Show password');
        btn.querySelector('i').className = show ? 'bi bi-eye-slash' : 'bi bi-eye';
    });
    document.querySelectorAll('[data-mz-password-form]').forEach(form => {
        const next = form.querySelector('[name="newPassword"]');
        const confirm = form.querySelector('[name="confirmPassword"]');

        // Step 1: the customer types their current password (never filled in by the browser) and we check it;
        // step 2: the new password twice. The server checks the current password again when saving.
        const current = form.querySelector('[data-mz-no-autofill]');
        const step1 = form.querySelector('[data-mz-step="1"]');
        const step2 = form.querySelector('[data-mz-step="2"]');
        const nextBtn = form.querySelector('[data-mz-step-next]');
        const error = form.querySelector('[data-mz-step-error]');
        const done = form.querySelector('[data-mz-step-done]');
        const dots = form.querySelectorAll('[data-mz-step-dot]');
        current.readOnly = true;
        current.value = '';
        current.addEventListener('focus', () => { current.readOnly = false; });
        const goTo = (n) => {
            step1.querySelector('.mz-pw').hidden = n === 2;
            step1.querySelector('label').hidden = n === 2;
            nextBtn.hidden = n === 2;
            step2.hidden = n === 1;
            done.hidden = n === 1;
            dots.forEach(d => d.classList.toggle('is-active', Number(d.dataset.mzStepDot) <= n));
            (n === 1 ? current : next).focus();
        };
        nextBtn.hidden = false;
        step2.hidden = true;
        const verify = async () => {
            error.hidden = true;
            if (!current.value) { error.textContent = 'Enter your current password.'; error.hidden = false; current.focus(); return; }
            nextBtn.disabled = true;
            try {
                const res = await mzFetch('/api/account/verify-password', { method: 'POST', body: JSON.stringify({ password: current.value }) });
                const data = await res.json();
                if (res.ok) { goTo(2); return; }
                error.textContent = data.error || 'That isn’t your current password.';
                error.hidden = false;
                current.select();
            } catch (e) {
                error.textContent = 'Could not reach MediZon. Check your connection.';
                error.hidden = false;
            } finally { nextBtn.disabled = false; }
        };
        nextBtn.addEventListener('click', verify);
        current.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); verify(); } });
        form.querySelector('[data-mz-step-back]').addEventListener('click', () => {
            current.value = '';
            next.value = '';
            confirm.value = '';
            goTo(1);
        });
        const check = () => {
            const bad = confirm.value !== '' && confirm.value !== next.value;
            confirm.classList.toggle('is-invalid', bad);
            confirm.setCustomValidity(bad ? 'The new passwords don’t match.' : '');
        };
        next.addEventListener('input', check);
        confirm.addEventListener('input', check);
    });

    // ---- delivery location: "Delivers to" in the header ----
    // The browser turns the device location, a pin on the map or a typed address into a PIN code through
    // /api/location (LocationIQ, or OpenStreetMap when it's off; India Post for PIN codes), which also checks it
    // against the admin's delivery areas and remembers it.
    // Geocoding helpers shared by the location picker and the address form
    const pinOf = (s) => { const p = String(s || '').replace(/\s+/g, ''); return /^[1-9][0-9]{5}$/.test(p) ? p : null; };
    const uniq = (list) => list.filter((v, i, all) => v && all.indexOf(v) === i);
    const labelOf = (p = {}) => uniq([p.area, p.city]).join(', ');
    const getJson = async (path) => {
        const res = await fetch(mzUrl(path), { credentials: 'same-origin', headers: { Accept: 'application/json' } });
        return { res, data: res.headers.get('content-type')?.includes('json') ? await res.json() : {} };
    };

    /** The address at a spot: { pincode, label, place }; place is null where the map has no address. */
    async function reverse(lat, lon) {
        const { res, data } = await getJson(`/api/location/reverse?lat=${(+lat).toFixed(6)}&lon=${(+lon).toFixed(6)}`);
        if (res.status === 404) return { pincode: null, label: '', place: null };
        if (!res.ok) throw new Error('geocoder');
        return { pincode: pinOf(data.place.pincode), label: labelOf(data.place), place: data.place };
    }

    /** Places matching what's typed: [{ title, subtitle, lat, lon, area, city, state, pincode ... }]. */
    async function suggestPlaces(q) {
        const { res, data } = await getJson('/api/location/suggest?q=' + encodeURIComponent(q));
        const places = res.ok ? (data.places || []) : [];
        return places;
    }


    // Leaflet + OpenStreetMap tiles, loaded the first time a map opens
    const loadLeaflet = () => window.L ? Promise.resolve() : new Promise((ok, fail) => {
        const css = document.createElement('link');
        css.rel = 'stylesheet';
        css.href = 'https://cdn.jsdelivr.net/npm/leaflet@1.9.4/dist/leaflet.css';
        css.integrity = 'sha384-sHL9NAb7lN7rfvG5lfHpm643Xkcjzp4jFvuavGOndn6pjVqS6ny56CAt3nsEVT4H';
        css.crossOrigin = 'anonymous';
        document.head.appendChild(css);
        const js = document.createElement('script');
        js.src = 'https://cdn.jsdelivr.net/npm/leaflet@1.9.4/dist/leaflet.js';
        js.integrity = 'sha384-cxOPjt7s7Iz04uaHJceBmS+qpjv2JkIHNVcuOrM+YHwZOmJGBXI00mdUXEq65HTH';
        js.crossOrigin = 'anonymous';
        js.onload = ok;
        js.onerror = fail;
        document.head.appendChild(js);
    });
    const tiles = () => L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
        maxZoom: 19, attribution: '&copy; OpenStreetMap contributors' });

    (function locationPicker() {
        const modal = document.getElementById('mzLocModal');
        if (!modal) return;
        const result = modal.querySelector('[data-mz-loc-result]');
        const gps = modal.querySelector('[data-mz-loc-gps]');
        const pinForm = modal.querySelector('[data-mz-loc-pin-form]');
        const pinInput = pinForm.querySelector('input');
        const search = modal.querySelector('[data-mz-loc-search]');
        const hits = modal.querySelector('[data-mz-loc-hits]');
        const mapWrap = modal.querySelector('[data-mz-loc-map-wrap]');
        const mapOpen = modal.querySelector('[data-mz-loc-map-open]');
        const mapText = modal.querySelector('[data-mz-loc-map-text]');
        const mapConfirm = modal.querySelector('[data-mz-loc-map-confirm]');


        function show(kind, text) {
            result.className = 'mz-loc-result is-' + kind;
            const icon = { ok: 'bi-check-circle-fill', off: 'bi-x-circle-fill', busy: 'bi-hourglass-split' }[kind];
            result.innerHTML = `<i class="bi ${icon}" aria-hidden="true"></i><span></span>`;
            result.querySelector('span').textContent = text;
            result.hidden = false;
        }

        // A product page shows when it arrives at this location: refresh it once the picker closes
        let locationChanged = false;
        modal.addEventListener('hidden.bs.modal', () => {
            if (locationChanged && document.querySelector('[data-mz-delivery]')) location.reload();
        });

        function updateHeader(data) {
            document.querySelectorAll('[data-mz-loc]').forEach(btn => {
                btn.classList.toggle('is-off', !data.serviceable);
                btn.querySelector('[data-mz-loc-k]').textContent = data.serviceable ? 'Delivers to' : 'We don’t deliver to';
                btn.querySelector('[data-mz-loc-v]').textContent = (data.label ? data.label + ' ' : '') + data.pincode;
                btn.setAttribute('aria-label', 'Change delivery location');
            });
            modal.dataset.pincode = data.pincode;
            locationChanged = true;
        }

        /** Checks and remembers a PIN code, or a saved address when {@code addressId} is given. */
        async function choose(pincode, label, addressId) {
            show('busy', addressId ? 'Checking this address…' : `Checking ${pincode}…`);
            try {
                const body = addressId ? { addressId } : { pincode, label: label || '' };
                const res = await mzFetch('/api/location', { method: 'POST', body: JSON.stringify(body) });
                const data = await res.json();
                if (!res.ok) { show('off', data.error || 'Could not check that PIN code.'); return; }
                updateHeader(data);
                modal.querySelectorAll('[data-mz-loc-address]').forEach(b =>
                    b.classList.toggle('is-selected', String(addressId || '') === b.dataset.mzLocAddress));
                if (data.serviceable) {
                    show('ok', `Great, we deliver to ${data.label ? data.label + ' ' : ''}${data.pincode}.`);
                    setTimeout(() => bootstrap.Modal.getInstance(modal)?.hide(), 1100);
                } else {
                    show('off', `Sorry, we don’t deliver to ${data.pincode} yet. Try another PIN code or address.`);
                }
            } catch (e) {
                show('off', 'Could not reach MediZon. Check your connection.');
            }
        }


        // Device location
        gps.addEventListener('click', () => {
            if (!navigator.geolocation) { show('off', 'This browser can’t share its location. Enter a PIN code instead.'); return; }
            show('busy', 'Finding where you are…');
            gps.disabled = true;
            navigator.geolocation.getCurrentPosition(async (pos) => {
                try {
                    const here = await reverse(pos.coords.latitude, pos.coords.longitude);
                    if (here.pincode) await choose(here.pincode, here.label);
                    else show('off', 'We couldn’t find a PIN code for your location. Enter it below.');
                } catch (e) {
                    show('off', 'Couldn’t look up your location right now. Enter a PIN code instead.');
                } finally { gps.disabled = false; }
            }, (err) => {
                gps.disabled = false;
                show('off', err.code === err.PERMISSION_DENIED
                    ? 'Location access is blocked. Allow it in your browser, or enter a PIN code.'
                    : 'Couldn’t get your location. Enter a PIN code instead.');
            }, { enableHighAccuracy: true, timeout: 15000, maximumAge: 60000 });
        });

        // Saved addresses
        modal.querySelectorAll('[data-mz-loc-address]').forEach(btn =>
            btn.addEventListener('click', () => choose(null, null, Number(btn.dataset.mzLocAddress))));

        // Typed PIN code
        pinInput.addEventListener('input', () => { pinInput.value = pinInput.value.replace(/\D/g, '').slice(0, 6); });
        pinForm.addEventListener('submit', (e) => {
            e.preventDefault();
            const pin = pinOf(pinInput.value);
            if (!pin) { show('off', 'Enter a valid 6 digit PIN code.'); pinInput.focus(); return; }
            choose(pin, '');
        });

        // Address search
        let searchTimer, searchSeq = 0;
        search.addEventListener('input', () => {
            clearTimeout(searchTimer);
            const q = search.value.trim();
            if (q.length < 3) { hits.replaceChildren(); return; }
            searchTimer = setTimeout(async () => {
                const seq = ++searchSeq;
                try {
                    const places = await suggestPlaces(q);
                    if (seq !== searchSeq) return;          // a newer search is on its way
                    hits.replaceChildren(...places.map(place => {
                        const li = document.createElement('li');
                        const btn = document.createElement('button');
                        btn.type = 'button';
                        const name = uniq([place.title, ...String(place.subtitle || '').split(', ')]).slice(0, 4).join(', ');
                        btn.textContent = name;
                        const pin = pinOf(place.pincode);
                        if (pin) {
                            const tag = document.createElement('span');
                            tag.className = 'mz-loc-hit-pin';
                            tag.textContent = pin;
                            btn.appendChild(tag);
                        }
                        btn.addEventListener('click', async () => {
                            hits.replaceChildren();
                            search.value = name;
                            if (pin) { choose(pin, labelOf(place)); return; }
                            try {
                                const spot = await reverse(place.lat, place.lon);
                                if (spot.pincode) choose(spot.pincode, spot.label || labelOf(place));
                                else show('off', 'That place has no PIN code on the map. Enter the PIN code instead.');
                            } catch (e) { show('off', 'Couldn’t look up that place. Enter the PIN code instead.'); }
                        });
                        li.appendChild(btn);
                        return li;
                    }));
                    if (!places.length) {
                        const li = document.createElement('li');
                        li.className = 'small text-muted px-2 py-1';
                        li.textContent = 'No places found. Try a nearby landmark or the PIN code.';
                        hits.appendChild(li);
                    }
                } catch (e) { /* offline: the PIN code box still works */ }
            }, 450);
        });

        // Pin on the map
        let map, marker, picked;
        async function pinned(latlng) {
            picked = null;
            mapConfirm.disabled = true;
            mapText.textContent = 'Looking up this spot…';
            try {
                const spot = await reverse(latlng.lat, latlng.lng);
                if (!spot.pincode) { mapText.textContent = 'No PIN code here. Move the pin a little or enter the PIN code.'; return; }
                picked = spot;
                mapText.textContent = `${spot.label ? spot.label + ' · ' : ''}PIN ${spot.pincode}`;
                mapConfirm.disabled = false;
            } catch (e) { mapText.textContent = 'Couldn’t look up this spot right now.'; }
        }
        mapOpen.addEventListener('click', async () => {
            mapWrap.hidden = !mapWrap.hidden;
            mapOpen.textContent = mapWrap.hidden ? 'Show map' : 'Hide map';
            if (mapWrap.hidden) return;
            try { await loadLeaflet(); } catch (e) { mapText.textContent = 'The map couldn’t load. Enter a PIN code instead.'; return; }
            if (!map) {
                const start = [20.5937, 78.9629];      // centre of India until we know better
                map = L.map(modal.querySelector('[data-mz-loc-map]')).setView(start, 5);
                tiles().addTo(map);
                marker = L.marker(start, { draggable: true }).addTo(map);
                marker.on('dragend', () => pinned(marker.getLatLng()));
                map.on('click', (e) => { marker.setLatLng(e.latlng); pinned(e.latlng); });
                if (navigator.geolocation) {
                    navigator.geolocation.getCurrentPosition((pos) => {
                        const here = [pos.coords.latitude, pos.coords.longitude];
                        map.setView(here, 16);
                        marker.setLatLng(here);
                        pinned(marker.getLatLng());
                    }, () => {}, { timeout: 10000, maximumAge: 60000 });
                }
            }
            setTimeout(() => map.invalidateSize(), 50);
        });
        mapConfirm.addEventListener('click', () => { if (picked) choose(picked.pincode, picked.label); });

        modal.addEventListener('show.bs.modal', () => {
            result.hidden = true;
            hits.replaceChildren();
            pinInput.value = modal.dataset.pincode || '';
        });
        modal.addEventListener('shown.bs.modal', () => { if (map) map.invalidateSize(); });
    })();

    // ---- address form: myself or someone else, address type, fill from this device's location, PIN code check ----
    document.querySelectorAll('[data-mz-address-form]').forEach(form => {
        const name = form.querySelector('[name="receiverName"]');
        const phone = form.querySelector('[name="receiverPhone"]');
        const mine = { name: form.dataset.myName || '', phone: form.dataset.myPhone || '' };
        const syncWho = (changed) => {
            const other = form.querySelector('[data-mz-for-whom]:checked')?.value === 'true';
            form.querySelector('[data-mz-receiver-title]').textContent = other ? 'Receiver’s details' : 'Your details';
            form.querySelector('[data-mz-receiver-name-label]').textContent = other ? 'Receiver’s name' : 'Your name';
            form.querySelector('[data-mz-receiver-phone-label]').textContent = other ? 'Receiver’s mobile number' : 'Your mobile number';
            if (!changed) return;
            if (other) {
                // Start empty for someone else, unless the customer already typed another person's details
                if (name.value === mine.name) name.value = '';
                if (phone.value === mine.phone) phone.value = '';
                name.focus();
            } else {
                if (!name.value) name.value = mine.name;
                if (!phone.value) phone.value = mine.phone;
            }
        };
        form.querySelectorAll('[data-mz-for-whom]').forEach(r => r.addEventListener('change', () => syncWho(true)));
        syncWho(false);

        const custom = form.querySelector('[data-mz-address-custom]');
        const syncType = () => {
            const other = form.querySelector('[data-mz-address-type]:checked')?.value === 'OTHER';
            custom.hidden = !other;
            if (other) custom.querySelector('input').focus();
        };
        form.querySelectorAll('[data-mz-address-type]').forEach(r => r.addEventListener('change', syncType));

        const field = (n) => form.querySelector(`[name="${n}"]`);
        const lat = form.querySelector('[data-mz-addr-lat]');
        const lon = form.querySelector('[data-mz-addr-lon]');
        const gpsMsg = form.querySelector('[data-mz-address-gps-msg]');
        const say = (text, bad) => {
            gpsMsg.textContent = text || '';
            gpsMsg.className = 'small mt-2 ' + (bad ? 'text-danger' : 'text-muted');
            gpsMsg.hidden = !text;
        };

        // Street, city and state fill in from the map and the PIN code, but never over what the customer typed
        form.querySelectorAll('[data-mz-addr-auto]').forEach(el => {
            if (el.value) el.dataset.typed = '1';     // saved values count as the customer's own
            el.addEventListener('input', () => { el.dataset.typed = el.value ? '1' : ''; });
        });
        const fill = (name, value, force) => {
            const el = field(name);
            if (!el || !value) return;
            if (force || !el.dataset.typed) { el.value = value; if (force) el.dataset.typed = ''; }
        };

        // ---- PIN code: India Post fills city, state and the areas list; we say whether we deliver there ----
        const pin = form.querySelector('[data-mz-address-pin]');
        const pinMsg = form.querySelector('[data-mz-address-pin-msg]');
        const localities = form.querySelector('[data-mz-addr-localities]');
        let lastPin = '';
        const checkPin = async (fromMap) => {
            const p = pinOf(pin.value);
            if (!p) { pinMsg.textContent = ''; lastPin = ''; localities.replaceChildren(); return; }
            if (p === lastPin) return;
            lastPin = p;
            try {
                const { res, data } = await getJson('/api/location/pincode?pincode=' + p);
                if (p !== lastPin || !res.ok) return;
                if (data.known) {
                    // A typed PIN code is the customer's word: its city and state win over empty or map-filled ones
                    fill('city', data.city, false);
                    fill('state', data.state, false);
                    localities.replaceChildren(...(data.localities || []).map(name => {
                        const o = document.createElement('option'); o.value = name; return o;
                    }));
                }
                const where = data.known ? ` (${uniq([data.city, data.state]).join(', ')})` : '';
                pinMsg.className = 'small ' + (data.serviceable ? 'text-success' : 'text-danger');
                pinMsg.innerHTML = data.serviceable
                    ? '<i class="bi bi-check-circle-fill me-1"></i><span></span>'
                    : '<i class="bi bi-x-circle-fill me-1"></i><span></span>';
                pinMsg.querySelector('span').textContent = data.serviceable
                    ? `We deliver to ${p}${where}.`
                    : (data.known || fromMap ? `Sorry, we don’t deliver to ${p}${where} yet.`
                        : `We couldn’t find ${p}. Check the PIN code.`);
            } catch (e) { pinMsg.textContent = ''; }
        };
        pin.addEventListener('input', () => { pin.value = pin.value.replace(/[^0-9 ]/g, ''); checkPin(false); });
        checkPin(false);

        // ---- Map: the pin stays in the middle; moving the map moves the address ----
        const box = form.querySelector('[data-mz-addr-mapbox]');
        const mapEl = form.querySelector('[data-mz-addr-map]');
        const tip = form.querySelector('[data-mz-addr-map-tip]');
        const mapOpen = form.querySelector('[data-mz-addr-map-open]');
        const spot = form.querySelector('[data-mz-addr-spot]');
        let map, quiet = false, moveTimer, moveSeq = 0;

        const showSpot = (place) => {
            if (!place) { spot.hidden = true; return; }
            spot.querySelector('[data-mz-addr-spot-title]').textContent = place.title;
            spot.querySelector('[data-mz-addr-spot-sub]').textContent =
                uniq([place.subtitle, place.pincode ? 'PIN ' + place.pincode : '']).join(' · ');
            spot.hidden = false;
        };

        /** Fills the address from a place: the map is the source of truth for street, city, state and PIN code. */
        const apply = (place) => {
            const street = uniq([place.building, place.road, place.area]);
            fill('area', street.join(', '), true);
            fill('city', place.city, true);
            fill('state', place.state, true);
            if (pinOf(place.pincode)) { pin.value = place.pincode; checkPin(true); }
            showSpot(place);
        };

        const setPin = (la, lo) => { lat.value = (+la).toFixed(6); lon.value = (+lo).toFixed(6); };

        async function openMap(la, lo, zoom) {
            box.hidden = false;
            mapOpen.hidden = true;
            try { await loadLeaflet(); } catch (e) { tip.textContent = 'The map couldn’t load. Type the address below.'; return; }
            if (!map) {
                map = L.map(mapEl, { zoomControl: true, attributionControl: true }).setView([la, lo], zoom);
                tiles().addTo(map);
                map.on('movestart', () => box.classList.add('is-moving'));
                map.on('moveend', () => {
                    box.classList.remove('is-moving');
                    const c = map.getCenter();
                    setPin(c.lat, c.lng);
                    if (quiet) { quiet = false; return; }
                    clearTimeout(moveTimer);
                    moveTimer = setTimeout(async () => {
                        const seq = ++moveSeq;
                        tip.textContent = 'Finding this address…';
                        try {
                            const here = await reverse(c.lat, c.lng);
                            if (seq !== moveSeq) return;
                            if (here.place) { apply(here.place); tip.textContent = 'Pin set. Move the map to adjust.'; }
                            else tip.textContent = 'No address here on the map. Type it below; the pin is still saved.';
                        } catch (e) { if (seq === moveSeq) tip.textContent = 'Couldn’t look up this spot. The pin is still saved.'; }
                    }, 350);
                });
            } else {
                // Moving the map ourselves: the place is already known. Without animation Leaflet fires
                // moveend right here, so the flag can't outlive this call.
                quiet = true;
                map.setView([la, lo], zoom, { animate: false });
                quiet = false;
            }
            setPin(la, lo);
            setTimeout(() => map.invalidateSize(), 60);
        }

        // Editing an address that already has a pin: show it, don't look it up again
        if (lat.value && lon.value) openMap(+lat.value, +lon.value, 18);

        // No search hit and no location: start where the device is, else the whole of India
        mapOpen.addEventListener('click', () => {
            const india = () => { openMap(20.5937, 78.9629, 5); tip.textContent = 'Zoom in and move the map to put the pin on your entrance'; };
            if (!navigator.geolocation) { india(); return; }
            navigator.geolocation.getCurrentPosition(async (pos) => {
                const { latitude: la, longitude: lo } = pos.coords;
                let place = null;
                try { place = (await reverse(la, lo)).place; } catch (e) { /* the pin still works */ }
                goTo(place, la, lo);
            }, india, { timeout: 8000, maximumAge: 60000 });
        });

        /** A suggestion or the device location: put the map there and fill the form. */
        async function goTo(place, la, lo) {
            await openMap(la, lo, 18);
            if (place) {
                apply(place);
                // A suggestion without a PIN code, or without street, area and city marked (partial): the address at
                // the spot fills them in, keeping the suggestion's own name and PIN code
                if (!pinOf(place.pincode) || place.partial) {
                    try {
                        const here = (await reverse(la, lo)).place;
                        if (here) apply({ ...here, title: place.title, subtitle: place.subtitle || here.subtitle,
                            building: place.building || here.building, pincode: pinOf(place.pincode) || here.pincode });
                    } catch (e) { /* the customer types it */ }
                }
            }
            tip.textContent = 'Move the map to put the pin on your entrance';
            field('addressLine').focus({ preventScroll: true });
        }

        // ---- Search suggestions while typing ----
        const search = form.querySelector('[data-mz-addr-search]');
        const hits = form.querySelector('[data-mz-addr-hits]');
        let found = [], active = -1, searchTimer, searchSeq = 0;
        const closeHits = () => { hits.hidden = true; search.setAttribute('aria-expanded', 'false'); active = -1; };
        const mark = (i) => {
            active = i;
            hits.querySelectorAll('[role="option"]').forEach((o, k) => o.setAttribute('aria-selected', String(k === i)));
            const el = hits.querySelector(`[data-i="${i}"]`);
            if (el) { el.scrollIntoView({ block: 'nearest' }); search.setAttribute('aria-activedescendant', el.id); }
        };
        const pick = (i) => {
            const place = found[i];
            if (!place) return;
            search.value = place.title;
            closeHits();
            say('');
            goTo(place, place.lat, place.lon);
        };
        const render = (places, q) => {
            found = places;
            active = -1;
            if (!places.length) {
                const li = document.createElement('li');
                li.className = 'mz-addr-hit-none';
                li.textContent = `No places found for “${q}”. Try a nearby landmark, or set the location on the map.`;
                hits.replaceChildren(li);
            } else {
                hits.replaceChildren(...places.map((p, i) => {
                    const li = document.createElement('li');
                    li.id = 'mzAddrHit' + i;
                    li.dataset.i = i;
                    li.setAttribute('role', 'option');
                    li.setAttribute('aria-selected', 'false');
                    li.innerHTML = '<i class="bi bi-geo-alt" aria-hidden="true"></i><span class="min-w-0"><strong></strong><small></small></span>';
                    li.querySelector('strong').textContent = p.title;
                    li.querySelector('small').textContent = uniq([p.subtitle, pinOf(p.pincode)]).join(' · ');
                    li.addEventListener('mousedown', (e) => e.preventDefault());      // keep focus in the box
                    li.addEventListener('click', () => pick(i));
                    return li;
                }));
            }
            hits.hidden = false;
            search.setAttribute('aria-expanded', 'true');
        };
        search.addEventListener('input', () => {
            clearTimeout(searchTimer);
            const q = search.value.trim();
            if (q.length < 3) { closeHits(); return; }
            searchTimer = setTimeout(async () => {
                const seq = ++searchSeq;
                try {
                    const places = await suggestPlaces(q);
                    if (seq === searchSeq && search.value.trim() === q) render(places, q);
                } catch (e) { /* offline: the fields below still work */ }
            }, 300);
        });
        search.addEventListener('keydown', (e) => {
            if (hits.hidden || !found.length) return;
            if (e.key === 'ArrowDown') { e.preventDefault(); mark(Math.min(found.length - 1, active + 1)); }
            else if (e.key === 'ArrowUp') { e.preventDefault(); mark(Math.max(0, active - 1)); }
            else if (e.key === 'Enter') { e.preventDefault(); pick(active < 0 ? 0 : active); }
            else if (e.key === 'Escape') closeHits();
        });
        // Enter in the search box must never submit the half-filled form
        search.addEventListener('keypress', (e) => { if (e.key === 'Enter') e.preventDefault(); });
        search.addEventListener('blur', () => setTimeout(closeHits, 150));
        search.addEventListener('focus', () => { if (found.length && search.value.trim().length >= 3) { hits.hidden = false; search.setAttribute('aria-expanded', 'true'); } });

        // ---- This device's location ----
        const gps = form.querySelector('[data-mz-address-gps]');
        gps.addEventListener('click', () => {
            if (!navigator.geolocation) { say('This browser can’t share its location. Search for your address instead.', true); return; }
            gps.disabled = true;
            say('Finding where you are…');
            navigator.geolocation.getCurrentPosition(async (pos) => {
                const { latitude: la, longitude: lo, accuracy } = pos.coords;
                try {
                    const here = await reverse(la, lo);
                    await goTo(here.place, la, lo);
                    say(accuracy > 100
                        ? 'Your location is approximate. Move the map so the pin is on your entrance.'
                        : 'Found you. Check the pin, then add your flat or house number.');
                } catch (e) {
                    await openMap(la, lo, 18);
                    say('Couldn’t look up the address here. The pin is set; type the address below.', true);
                } finally { gps.disabled = false; }
            }, (err) => {
                gps.disabled = false;
                say(err.code === err.PERMISSION_DENIED ? 'Location access is blocked. Allow it in your settings, or search for your address.'
                    : 'Couldn’t get your location. Search for your address instead.', true);
            }, { enableHighAccuracy: true, timeout: 15000, maximumAge: 30000 });
        });
    });

    // ---- phones: highlight the tab bar entry for this section ----
    document.querySelectorAll('.mz-tabbar [data-mz-tab]').forEach(tab => {
        const path = location.pathname.slice(base.length) || '/';
        const on = tab.dataset.mzTab.split(' ').some(p => p === '/' ? path === '/' : path === p || path.startsWith(p + '/'));
        tab.classList.toggle('active', on);
        if (on) tab.setAttribute('aria-current', 'page');
    });

    // ---- language: the footer picker translates the whole site through Google's website translator ----
    // The choice lives in Google's own "googtrans" cookie; its script is only loaded once a language other than English is picked.
    (function () {
        // The footer picker and the one on the Settings page
        const pickers = document.querySelectorAll('[data-mz-lang]');
        const match = document.cookie.match(/(?:^|;\s*)googtrans=\/[^/;]*\/([^;]+)/);
        const lang = match ? decodeURIComponent(match[1]) : 'en';
        pickers.forEach(picker => {
            picker.value = [...picker.options].some(o => o.value === lang) ? lang : 'en';
            picker.addEventListener('change', () => {
                const host = location.hostname;
                // Google may have written the cookie on the bare host or the dotted domain: clear every copy
                ['', host, '.' + host].forEach(d => {
                    document.cookie = 'googtrans=; path=/; max-age=0' + (d ? '; domain=' + d : '');
                });
                if (picker.value !== 'en') document.cookie = 'googtrans=/en/' + picker.value + '; path=/; max-age=31536000; samesite=lax';
                location.reload();
            });
        });
        if (lang === 'en') return;
        const holder = document.createElement('div');
        holder.id = 'mzTranslate';
        holder.hidden = true;
        document.body.appendChild(holder);
        window.mzTranslateInit = () => new google.translate.TranslateElement({ pageLanguage: 'en', autoDisplay: false }, 'mzTranslate');
        const script = document.createElement('script');
        script.src = 'https://translate.google.com/translate_a/element.js?cb=mzTranslateInit';
        script.async = true;
        document.body.appendChild(script);
    })();

    // ---- help centre: filter questions as you type; topic chips only for sections on this page ----
    (function () {
        const search = document.querySelector('[data-mz-help-search]');
        if (!search) return;
        const groups = [...document.querySelectorAll('.mz-faq-group')];
        const empty = document.querySelector('[data-mz-help-empty]');
        document.querySelectorAll('[data-mz-help-topic]').forEach(chip => {
            if (!document.getElementById('help-' + chip.dataset.mzHelpTopic)) chip.remove();
        });
        // A link to a topic (from the footer) opens its first answer
        const target = location.hash && document.getElementById(decodeURIComponent(location.hash.slice(1)));
        if (target && target.classList.contains('mz-faq-group')) target.querySelector('details')?.setAttribute('open', '');

        search.addEventListener('input', () => {
            const words = search.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
            let shown = 0;
            groups.forEach(g => {
                let inGroup = 0;
                g.querySelectorAll('.mz-faq-item').forEach(item => {
                    const hit = words.every(w => item.textContent.toLowerCase().includes(w));
                    item.hidden = !hit;
                    if (words.length) item.open = hit && inGroup === 0;   // open the best (first) answer in each group
                    if (hit) inGroup++;
                });
                g.hidden = inGroup === 0;
                shown += inGroup;
            });
            if (empty) empty.hidden = shown > 0;
        });
    })();

    // ---- Dark mode switches: Settings, and the footer for signed-out visitors (saved by theme.js in this browser) ----
    (() => {
        const switches = [...document.querySelectorAll('[data-mz-pref-dark]')];
        if (!switches.length || !window.mzPrefs) return;
        const show = () => {
            const dark = document.documentElement.dataset.theme === 'dark';
            switches.forEach(s => { s.checked = dark; });
        };
        switches.forEach(s => s.addEventListener('change', () => { window.mzPrefs.save({ theme: s.checked ? 'dark' : 'light' }); show(); }));
        window.addEventListener('storage', show);
        show();
    })();

    // ---- Scheduled downtime banner: shown until it's over, unless closed for this downtime ----
    (() => {
        const banner = document.querySelector('[data-mz-maint]');
        if (!banner) return;
        const key = 'mz_maint_closed';
        let closed = null;
        try { closed = localStorage.getItem(key); } catch (e) { /* private mode */ }
        if (closed === banner.dataset.mzMaint) return;
        banner.hidden = false;
        banner.querySelector('[data-mz-maint-close]').addEventListener('click', () => {
            banner.hidden = true;
            try { localStorage.setItem(key, banner.dataset.mzMaint); } catch (e) { /* this page only */ }
        });
    })();

    // ---- Sign in with Google (website): carries the "Keep me signed in" box along. The app opens the phone's own
    //      Google account picker instead (app.js). ----
    document.addEventListener('click', (e) => {
        const btn = e.target.closest('a[data-mz-google]');
        if (!btn || window.MediZonApp) return;
        const remember = document.getElementById('remember');
        const url = new URL(btn.href, location.href);
        if (remember && remember.checked) url.searchParams.set('remember', 'true');
        else url.searchParams.delete('remember');
        btn.href = url.toString();
    });

    // ---- Copy buttons (2FA key, backup codes): <button data-mz-copy="selector"> ----
    document.addEventListener('click', (e) => {
        const btn = e.target.closest('[data-mz-copy]');
        if (!btn) return;
        const src = document.querySelector(btn.dataset.mzCopy);
        if (!src) return;
        const items = src.querySelectorAll('li');
        const text = items.length ? Array.from(items, (li) => li.textContent.trim()).join('\n') : src.textContent.replace(/\s+/g, '');
        const done = () => {
            const was = btn.innerHTML;
            btn.innerHTML = '<i class="bi bi-check2 me-1"></i>Copied';
            setTimeout(() => { btn.innerHTML = was; }, 1600);
        };
        if (navigator.clipboard && window.isSecureContext) {
            navigator.clipboard.writeText(text).then(done, () => {});
        } else {
            const ta = document.createElement('textarea');
            ta.value = text;
            ta.style.position = 'fixed';
            ta.style.opacity = '0';
            document.body.appendChild(ta);
            ta.select();
            try { document.execCommand('copy'); done(); } catch (err) { /* nothing to copy with */ }
            ta.remove();
        }
    });

    // ---- Print only the backup codes ----
    document.addEventListener('click', (e) => {
        if (!e.target.closest('[data-mz-print-codes]')) return;
        if (window.MediZonApp && typeof window.MediZonApp.print === 'function') {
            window.MediZonApp.print('MediZon backup codes');
            return;
        }
        document.body.classList.add('mz-print-codes');
        window.print();
        setTimeout(() => document.body.classList.remove('mz-print-codes'), 500);
    });

    // ---- Checkout: Upload prescription or No prescription ----
    // Each option shows its own part below; "Pay now" waits for a choice, and for an upload with "Upload prescription".
    // The choice is remembered with the cart, so it's still there after uploading and coming back.
    (function () {
        const box = document.querySelector('[data-mz-rx-choice]');
        if (!box) return;
        const pay = document.querySelector('[data-mz-pay]');
        const sync = () => {
            const picked = box.querySelector('input[name="rx"]:checked')?.value || '';
            box.querySelectorAll('[data-mz-rx-pane]').forEach(p => { p.hidden = p.dataset.mzRxPane !== picked; });
            if (pay) {
                const ready = picked === 'CONSULT' || (picked === 'UPLOAD' && box.dataset.uploaded === 'true');
                pay.disabled = pay.dataset.blocked === 'true' || !ready;
            }
            return picked;
        };
        box.addEventListener('change', (e) => {
            if (!e.target.matches('input[name="rx"]')) return;
            const picked = sync();
            mzFetch('/checkout/prescription?rx=' + encodeURIComponent(picked), { method: 'POST' }).catch(() => {});
        });
        sync();
    })();
    // Pharmacist queue: Approve unlocks once the file has been opened (the server checks it too)
    document.querySelectorAll('[data-mz-rx-card]').forEach(card => {
        const open = card.querySelector('[data-mz-rx-open]');
        if (!open) return;
        open.addEventListener('click', () => {
            card.querySelectorAll('[data-mz-rx-approve]').forEach(b => { b.disabled = false; });
            card.querySelector('[data-mz-rx-open-hint]')?.remove();
            open.classList.replace('btn-primary', 'btn-outline-primary');
        });
    });

    // Prescription edit screen: add and remove medicine rows (blank rows are ignored by the server)
    document.querySelectorAll('[data-mz-med-list]').forEach(list => {
        const rows = list.querySelector('[data-mz-med-rows]');
        const tpl = list.querySelector('[data-mz-med-template]');
        const add = list.querySelector('[data-mz-med-add]');
        const empty = list.querySelector('[data-mz-med-empty]');
        const max = Number(list.dataset.max || 20);
        let seq = 0;
        const sync = () => {
            const n = rows.querySelectorAll('[data-mz-med-row]').length;
            add.disabled = n >= max;
            if (empty) empty.hidden = n > 0;
        };
        rows.addEventListener('click', (e) => {
            const btn = e.target.closest('[data-mz-med-remove]');
            if (!btn) return;
            btn.closest('[data-mz-med-row]').remove();
            sync();
        });
        add.addEventListener('click', () => {
            const row = tpl.content.firstElementChild.cloneNode(true);
            row.querySelectorAll('input').forEach(input => {   // label each new field for screen readers
                const id = 'mznew' + (seq++);
                input.id = id;
                input.previousElementSibling?.setAttribute('for', id);
            });
            rows.appendChild(row);
            row.querySelector('input').focus();
            sync();
        });
        sync();
    });
})();
