/*
 * Android app only: what shows while the next screen loads. No spinner and no bar at the top: the moment a link is
 * tapped, a skeleton of the screen being opened takes over (its app bar, its cards, its rows) with a line of text about
 * what's being fetched. Small actions that come back to the same screen (saving a dose, adding to the cart) keep the
 * page in view and show the text in a small floating message instead.
 *   mzLoader.open(url)            the skeleton for the screen at that address
 *   mzLoader.submit(form, button) a form being sent: a skeleton for sign-in and searches, the message for the rest
 *   mzLoader.show(kind, options)  a skeleton by name
 *   mzLoader.hide()
 */
(() => {
    const base = (document.querySelector('meta[name="mz_base"]')?.content || '/').replace(/\/$/, '');
    const SLOW_MS = 8000;       // say the connection is slow, and offer a way back to the page
    const TURN_MS = 1500;       // each line of text

    // path (without the app's base), skeleton, title in the app bar (none: the search box), icon, lines of text
    const SCREENS = [
        [/^\/$/, 'home', null, 'bi-heart-pulse', ['Opening your pharmacy', 'Checking today’s doses', 'Looking for good prices']],
        [/^\/medicines$/, 'shop', null, 'bi-capsule', ['Finding medicines near you', 'Checking stock at your store', 'Getting today’s prices']],
        [/^\/medicines\/[^/]+\/price-history$/, 'detail', 'Price history', 'bi-graph-up-arrow', ['Looking up past prices']],
        [/^\/medicines\/[^/]+$/, 'product', null, 'bi-capsule-pill', ['Getting the details', 'Checking today’s price', 'Working out delivery']],
        [/^\/cart$/, 'cart', 'Your cart', 'bi-cart3', ['Getting your cart ready', 'Checking stock at your store', 'Adding up the bill']],
        [/^\/checkout\/coupons$/, 'list', 'Coupons', 'bi-ticket-perforated', ['Looking for coupons', 'Checking what works on your cart']],
        [/^\/checkout\/payment$/, 'form', 'Payment', 'bi-shield-lock', ['Setting up secure payment', 'Getting your payment options']],
        [/^\/checkout$/, 'checkout', 'Checkout', 'bi-bag-check', ['Preparing your order', 'Checking your address', 'Working out delivery']],
        [/^\/orders$/, 'orders', 'Your orders', 'bi-box-seam', ['Finding your orders', 'Checking where they are']],
        [/^\/orders\/[^/]+\/invoice$/, 'detail', 'Tax invoice', 'bi-receipt', ['Getting your invoice']],
        [/^\/orders\/[^/]+\/return$/, 'form', 'Return or exchange', 'bi-arrow-return-left', ['Checking what can go back']],
        [/^\/orders\/[^/]+$/, 'detail', 'Order details', 'bi-truck', ['Finding your order', 'Checking where it is']],
        [/^\/plans\/[^/]+\/history$/, 'list', 'Dose history', 'bi-clock-history', ['Looking back at past doses']],
        [/^\/plans\/.+$/, 'form', 'Medicine', 'bi-alarm', ['Getting the schedule ready']],
        [/^\/plans$/, 'plans', 'My medicines', 'bi-alarm', ['Opening your medicines', 'Checking today’s doses', 'Counting what’s left at home']],
        [/^\/prescriptions$/, 'list', 'Prescriptions', 'bi-file-earmark-medical', ['Finding your prescriptions']],
        [/^\/prescriptions\/.+$/, 'detail', 'Prescription', 'bi-file-earmark-medical', ['Opening the prescription']],
        [/^\/you$/, 'menu', 'Account', 'bi-person', ['Opening your account']],
        [/^\/account$/, 'menu', 'Account settings', 'bi-gear', ['Opening your settings']],
        [/^\/account\/.+$/, 'list', 'Account', 'bi-shield-check', ['Checking your account']],
        [/^\/profile$/, 'form', 'Profile', 'bi-person', ['Opening your profile']],
        [/^\/addresses$/, 'list', 'Saved addresses', 'bi-geo-alt', ['Finding your addresses']],
        [/^\/addresses\/.+$/, 'form', 'Delivery address', 'bi-geo-alt', ['Getting the address form ready']],
        [/^\/billing-address$/, 'form', 'Billing address', 'bi-receipt', ['Opening your billing address']],
        [/^\/members$/, 'list', 'Family members', 'bi-people', ['Getting the family together']],
        [/^\/wallet\/add$/, 'form', 'Add money', 'bi-wallet2', ['Setting up secure payment', 'Getting your payment options']],
        [/^\/wallet$/, 'list', 'MediZon Money', 'bi-wallet2', ['Checking your balance', 'Getting recent activity']],
        [/^\/notifications$/, 'list', 'Notifications', 'bi-bell', ['Checking what’s new']],
        [/^\/notifications\/settings$/, 'form', 'Alerts on this device', 'bi-phone-vibrate', ['Checking this device’s alerts']],
        [/^\/notifications\/.+$/, 'detail', 'Notification', 'bi-bell', ['Opening it']],
        [/^\/health-summary$/, 'form', 'Monthly health summary', 'bi-envelope-paper-heart', ['Opening your health summary']],
        [/^\/support\/tickets\/.+$/, 'chat', 'Support ticket', 'bi-chat-dots', ['Opening the conversation']],
        [/^\/support\/new$/, 'form', 'Raise a ticket', 'bi-headset', ['Getting the form ready']],
        [/^\/support$/, 'list', 'Help & support', 'bi-headset', ['Finding answers and your tickets']],
        [/^\/help$/, 'list', 'Help & FAQ', 'bi-question-circle', ['Finding answers']],
        [/^\/(login|register|forgot-password|verify-code|verify-email|reset-password)(\/.*)?$/, 'auth', null, 'bi-shield-lock', ['One moment']],
    ];
    const OTHER = [null, 'list', 'MediZon', 'bi-capsule', ['Just a moment']];

    // Forms: path, text, and a skeleton when the next screen is a different one
    const ACTIONS = [
        [/^\/login$/, 'Signing you in', 'home', ['Signing you in', 'Fetching your medicines', 'Checking today’s doses']],
        [/^\/login\/.+$/, 'Checking your code'],
        [/^\/logout$/, 'Signing you out', 'home', ['Signing you out safely']],
        [/^\/register$/, 'Creating your account'],
        [/^\/(forgot-password|resend-code|verify-email\/resend)$/, 'Sending your code'],
        [/^\/verify-(code|email)$/, 'Checking your code'],
        [/^\/reset-password$/, 'Changing your password'],
        [/^\/cart\/add$/, 'Adding to your cart'],
        [/^\/cart\/.+\/remove$/, 'Removing from your cart'],
        [/^\/checkout\/coupon$/, 'Applying your coupon'],
        [/^\/checkout\/coupon\/remove$/, 'Removing the coupon'],
        [/^\/orders\/.+\/cancel$/, 'Cancelling your order'],
        [/^\/orders\/.+\/buy-again$/, 'Adding these to your cart'],
        [/^\/orders\/.+\/invoice\/email$/, 'Emailing your invoice'],
        [/^\/orders\/.+\/review$/, 'Sending your review'],
        [/^\/orders\/.+\/return$/, 'Sending your request'],
        [/^\/plans\/.+\/dose$/, 'Saving your dose'],
        [/^\/plans\/.+\/reorder$/, 'Adding a refill to your cart'],
        [/^\/plans\/.+\/toggle$/, 'Updating your reminders'],
        [/^\/plans\/save$/, 'Setting your reminders'],
        [/^\/prescriptions\/.+\/cart$/, 'Adding these to your cart'],
        [/\/(delete|remove|discard|forget)$/, 'Removing it'],
        [/^\/addresses\/save$/, 'Saving your address'],
        [/^\/members$/, 'Saving family member'],
        [/^\/(support\/new|support\/tickets\/.+)$/, 'Sending to our support team'],
        [/^\/account\/.*sign-out.*$/, 'Signing out that device'],
        [/^\/notifications\/settings$/, 'Saving for this device'],
    ];

    const pathOf = (url) => {
        const p = url.pathname;
        const rest = base && p.startsWith(base + '/') ? p.slice(base.length) : p;
        return rest.replace(/;[^/]*/g, '').replace(/(.)\/+$/, '$1') || '/';
    };
    const screenFor = (url) => {
        const p = pathOf(url);
        return SCREENS.find(s => s[0].test(p)) || OTHER;
    };

    // ---- The skeletons: b = a grey block (width, height in rem), shaped like the screens in app-screens.css ----
    const b = (w, h, cls) => `<span class="sk ${cls || ''}" style="width:${w};height:${h}rem"></span>`;
    const card = (inner, cls) => `<div class="sk-card ${cls || ''}">${inner}</div>`;
    const times = (n, f) => Array.from({ length: n }, (_, i) => f(i)).join('');
    const row = (i) => `<div class="sk-row">${b('2.75rem', 2.75, 'is-round')}<div class="sk-lines">${b(i % 2 ? '58%' : '70%', .85)}${b(i % 2 ? '80%' : '46%', .7)}</div></div>`;
    const product = () => card(b('100%', 7, 'is-img') + b('85%', .85) + b('50%', .7) + `<div class="sk-split">${b('3.5rem', 1)}${b('3.6rem', 2)}</div>`, 'is-tight');
    const BODIES = {
        home: () => `${b('100%', 9.5, 'is-banner')}<div class="sk-quick">${times(4, () => `<div>${b('3.5rem', 3.5, 'is-tile')}${b('3rem', .6)}</div>`)}</div>`
            + card(b('40%', 1) + times(2, row)) + card(b('55%', 1) + `<div class="sk-grid">${times(4, () => `<div>${b('100%', 6, 'is-img')}${b('80%', .75)}${b('45%', .75)}</div>`)}</div>`),
        shop: () => `<div class="sk-chips">${['3rem', '5rem', '6rem', '5.5rem', '4rem'].map(w => b(w, 2.1, 'is-pill')).join('')}</div><div class="sk-grid">${times(6, product)}</div>`,
        product: () => `${b('100%', 17, 'is-img')}${b('70%', 1.5)}${b('45%', .9)}<div class="sk-split is-start">${b('5.5rem', 1.7)}${b('4rem', 1)}</div>` + card(row(0)) + card(b('50%', 1) + b('100%', .75) + b('92%', .75) + b('64%', .75)),
        cart: () => times(3, () => card(`<div class="sk-row">${b('4.6rem', 4.6, 'is-tile')}<div class="sk-lines">${b('75%', .9)}${b('50%', .7)}<div class="sk-split">${b('5rem', 1.7, 'is-pill')}${b('3.4rem', 1)}</div></div></div>`)) + card(times(3, () => `<div class="sk-split">${b('35%', .8)}${b('4rem', .8)}</div>`)),
        checkout: () => card(b('45%', 1) + row(0) + row(1)) + card(row(0)) + card(b('40%', 1) + times(4, () => `<div class="sk-split">${b('50%', .8)}${b('4rem', .8)}</div>`)),
        orders: () => `<div class="sk-chips">${times(4, () => b('5.8rem', 2.3, 'is-pill'))}</div>` + times(3, () => card(row(0) + `<div class="sk-row">${times(3, () => b('3.2rem', 3.2, 'is-tile'))}</div><div class="sk-split">${b('4rem', 1)}${b('6rem', 1)}</div>`)),
        plans: () => `<div class="sk-chips">${times(4, () => b('5.5rem', 2.6, 'is-pill'))}</div>` + card(b('30%', 1) + times(3, row)) + times(2, () => card(b('60%', 1.1) + b('80%', .75) + b('100%', .5) + `<div class="sk-row">${b('8rem', 2.4, 'is-pill')}${b('4rem', 2.4, 'is-pill')}</div>`)),
        detail: () => card(b('40%', .8) + b('70%', 1.4) + b('55%', .8), 'is-tall') + card(times(3, row)) + card(b('45%', 1) + b('100%', .75) + b('80%', .75)),
        list: () => times(5, (i) => card(row(i) + b('88%', .7))),
        form: () => card(b('45%', 1.1) + times(4, () => b('30%', .75) + b('100%', 3.1, 'is-field'))) + b('100%', 3.1, 'is-field'),
        menu: () => card(row(0)) + `<div class="sk-quick">${times(4, () => `<div>${b('3.5rem', 3.5, 'is-tile')}${b('3rem', .6)}</div>`)}</div>` + times(2, () => card(times(3, row))),
        chat: () => card(row(0)) + `<div class="sk-chat">${b('70%', 4, 'is-bubble')}${b('58%', 3, 'is-bubble is-mine')}${b('76%', 5, 'is-bubble')}${b('48%', 3, 'is-bubble is-mine')}</div>`,
        auth: () => card(b('45%', 1.5) + b('70%', .8) + times(2, () => b('30%', .75) + b('100%', 3.1, 'is-field')) + b('100%', 3.1, 'is-field')),
    };

    const el = (cls, html) => { const d = document.createElement('div'); d.className = cls; if (html) d.innerHTML = html; return d; };
    let box = null, pill = null, turn = null, slow = null, wait = null;

    // Lines of text that take turns; the last one stays
    const talk = (node, lines) => {
        clearInterval(turn);
        let i = 0;
        node.textContent = lines[0];
        if (lines.length < 2) return;
        turn = setInterval(() => {
            i++;
            node.classList.remove('is-in');
            void node.offsetWidth;                  // restarts the fade
            node.textContent = lines[i];
            node.classList.add('is-in');
            if (i === lines.length - 1) clearInterval(turn);
        }, TURN_MS);
    };

    // The next screen is often here in a blink: only a wait worth showing brings up the skeleton
    const GRACE_MS = 140;
    const show = (kind, o) => { hide(); wait = setTimeout(draw, GRACE_MS, kind, o); };
    const draw = (kind, o = {}) => {
        hide();
        const auth = kind === 'auth';
        const bar = auth ? '' : o.title
            ? `<div class="sk-bar">${o.tab ? '' : '<i class="bi bi-arrow-left" aria-hidden="true"></i>'}<span></span></div>`
            : `<div class="sk-bar is-search"><div class="sk-search"><i class="bi bi-search" aria-hidden="true"></i><em></em></div></div>`;
        box = el('mz-load' + (auth ? ' is-auth' : ''), bar
            + `<div class="sk-say" role="status"><span class="sk-ico"><i class="bi ${o.icon || 'bi-capsule'}" aria-hidden="true"></i></span>`
            + `<span class="sk-text"><strong class="is-in"></strong><small></small></span></div>`
            + `<div class="sk-body" aria-hidden="true">${(BODIES[kind] || BODIES.list)()}</div>`);
        if (o.title) box.querySelector('.sk-bar span').textContent = o.title;
        const find = box.querySelector('.sk-search em');
        if (find) find.textContent = o.query || 'Search medicines, salts or brands';
        // The bottom tabs stay in view, except where the next screen has none
        const tabs = document.querySelector('.mz-tabbar');
        const covers = auth || kind === 'checkout' || o.title === 'Payment' || o.title === 'Add money' || !tabs || !tabs.offsetHeight;
        box.style.bottom = covers ? '0' : tabs.offsetHeight + 'px';
        if (covers) box.classList.add('is-over');
        document.body.appendChild(box);
        document.documentElement.classList.add('mz-loading');
        talk(box.querySelector('.sk-text strong'), o.lines || ['Just a moment']);
        slow = setTimeout(() => {
            if (!box) return;
            clearInterval(turn);
            box.querySelector('.sk-text strong').textContent = navigator.onLine ? 'Taking longer than usual' : 'You’re offline';
            const s = box.querySelector('.sk-text small');
            s.textContent = navigator.onLine ? 'Your connection looks slow. ' : 'We’ll open it when you’re connected. ';
            const stay = document.createElement('button');
            stay.type = 'button';
            stay.textContent = 'Go back';
            stay.addEventListener('click', () => { window.stop(); hide(); });
            s.append(stay);
        }, SLOW_MS);
    };

    const say = (text) => {
        hide();
        pill = el('mz-load-pill', '<span class="sk-dots" aria-hidden="true"><i></i><i></i><i></i></span><span></span>');
        pill.setAttribute('role', 'status');
        pill.lastElementChild.textContent = text;
        document.body.appendChild(pill);
        slow = setTimeout(hide, 30000);     // a page that never came: don't leave it there
    };

    function hide() {
        clearInterval(turn);
        clearTimeout(slow);
        clearTimeout(wait);
        wait = null;
        if (box) box.remove();
        if (pill) pill.remove();
        box = pill = null;
        document.documentElement.classList.remove('mz-loading');
        document.querySelectorAll('.is-busy[data-mz-loader]').forEach(x => { x.classList.remove('is-busy'); delete x.dataset.mzLoader; });
    }

    const open = (to) => {
        const url = new URL(to, location.href);
        const [, kind, title, icon, lines] = screenFor(url);
        const q = (url.searchParams.get('q') || '').trim();
        const category = url.searchParams.get('category');
        const text = pathOf(url) !== '/medicines' ? lines
            : q ? ['Searching for “' + q.slice(0, 28) + '”', 'Checking brands and salts', 'Getting today’s prices']
            : category ? ['Finding ' + category.toLowerCase(), 'Checking stock at your store'] : lines;
        show(kind, { title, icon, lines: text, query: q, tab: /^\/(cart|plans|you)$/.test(pathOf(url)) });
    };

    const submit = (form, button) => {
        const url = new URL((button && button.getAttribute('formaction')) || form.getAttribute('action') || location.href, location.href);
        if ((form.method || 'get').toLowerCase() === 'get') {
            new FormData(form).forEach((v, k) => { if (typeof v === 'string') url.searchParams.set(k, v); });
            open(url);
            return;
        }
        const act = ACTIONS.find(a => a[0].test(pathOf(url)));
        if (act && act[2]) show(act[2], { icon: 'bi-heart-pulse', lines: act[3] });
        else say(act ? act[1] : 'Saving');
        if (button) { button.classList.add('is-busy'); button.dataset.mzLoader = ''; }
    };

    // Back to an earlier screen is usually instant (kept pages); the skeleton shows only if it isn't
    const back = () => { hide(); wait = setTimeout(draw, 500, 'list', { title: 'MediZon', lines: ['Going back'] }); };

    window.mzLoader = { open, submit, show, say, back, hide, active: () => !!(box || pill || wait) };
})();
