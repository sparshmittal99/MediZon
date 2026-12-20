/* MediZon Assistant: the floating chat in the bottom-right corner.
   Talks to /api/assistant (which forwards to the built-in Python assistant). The conversation lives in the
   server session, so it carries on across pages; whether the panel is open is remembered per tab.
   Voice (voice.js): the mic speaks a message, WhatsApp style; a question asked by voice is answered aloud, every reply
   has a speaker button, and the header's speaker reads all replies aloud (remembered on this device).
   Camera (photo.js): photograph a strip or box and the assistant tells you about that medicine. */
(function () {
    const root = document.getElementById('mzBot');
    if (!root) return;

    const panel = root.querySelector('.mz-bot-panel');
    const launcher = root.querySelector('.mz-bot-launcher');
    const log = root.querySelector('.mz-bot-log');
    const chipsBar = root.querySelector('.mz-bot-chips');
    const form = root.querySelector('.mz-bot-form');
    const input = root.querySelector('.mz-bot-input');
    const sendBtn = root.querySelector('.mz-bot-send');
    const micBtn = root.querySelector('.mz-bot-mic');
    const camBtn = root.querySelector('.mz-bot-cam');
    const photo = window.mzPhoto;
    const voiceToggle = root.querySelector('[data-mz-bot-voice]');
    const voice = window.mzVoice;
    const status = root.querySelector('[data-mz-bot-status]');
    const teaser = root.querySelector('.mz-bot-teaser');
    const firstName = root.dataset.firstName || '';
    const isAdmin = root.dataset.role === 'admin';

    const store = {
        get(k) { try { return sessionStorage.getItem(k); } catch (e) { return null; } },
        set(k, v) { try { sessionStorage.setItem(k, v); } catch (e) { /* private mode */ } },
        del(k) { try { sessionStorage.removeItem(k); } catch (e) { /* private mode */ } },
    };
    const url = (path) => (typeof path === 'string' && path.startsWith('/')) ? mzUrl(path) : path;
    let loaded = false, busy = false;
    const local = {
        get(k) { try { return localStorage.getItem(k); } catch (e) { return null; } },
        set(k, v) { try { if (v) localStorage.setItem(k, v); else localStorage.removeItem(k); } catch (e) { /* private mode */ } },
    };

    // ---------------------------------------------------------------- text formatting (safe: escape first)
    function esc(s) {
        return String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    }
    function format(text) {
        return esc(text)
            .replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
            .replace(/(^|[\s(])_(.+?)_(?=[\s.,)!?]|$)/g, '$1<em>$2</em>')
            .replace(/\n/g, '<br>');
    }

    // ---------------------------------------------------------------- rendering
    function scrollDown() { log.scrollTop = log.scrollHeight; }

    function bubble(from, text) {
        const el = document.createElement('div');
        el.className = 'mz-bot-msg ' + (from === 'user' ? 'is-user' : 'is-bot');
        el.innerHTML = format(text);
        if (from !== 'user' && voice && voice.canSpeak() && text && text.trim()) {
            const say = document.createElement('button');
            say.type = 'button';
            say.className = 'mz-bot-say';
            say.setAttribute('aria-label', 'Read this aloud');
            say.title = 'Read aloud';
            say.innerHTML = '<i class="bi bi-volume-up"></i>';
            say.addEventListener('click', () => el.classList.contains('is-speaking') ? voice.stopSpeaking() : speak(el, text));
            el.appendChild(say);
        }
        log.appendChild(el);
        return el;
    }

    // ---------------------------------------------------------------- reading replies aloud
    function speak(el, text) {
        if (!voice || !voice.canSpeak()) return;
        log.querySelectorAll('.mz-bot-msg.is-speaking').forEach(b => b.classList.remove('is-speaking'));
        el.classList.add('is-speaking');
        voice.speak(text, () => el.classList.remove('is-speaking'));
    }

    const readAloud = () => local.get('mzBotReadAloud') === '1';
    function showReadAloud() {
        if (!voiceToggle) return;
        const on = readAloud();
        voiceToggle.hidden = !(voice && voice.canSpeak());
        voiceToggle.setAttribute('aria-pressed', String(on));
        voiceToggle.title = on ? 'Reading replies aloud (tap to stop)' : 'Read replies aloud';
        voiceToggle.querySelector('i').className = 'bi ' + (on ? 'bi-volume-up-fill' : 'bi-volume-mute');
    }
    if (voiceToggle) {
        showReadAloud();
        voiceToggle.addEventListener('click', () => {
            local.set('mzBotReadAloud', readAloud() ? null : '1');
            if (!readAloud() && voice) voice.stopSpeaking();
            showReadAloud();
        });
    }

    function actionButton(a) {
        if (a.href) {
            const link = document.createElement('a');
            link.className = 'btn btn-sm ' + (a.primary ? 'btn-primary' : 'btn-outline-primary');
            link.href = url(a.href);
            link.textContent = a.label;
            return link;
        }
        const b = document.createElement('button');
        b.type = 'button';
        b.className = 'btn btn-sm ' + (a.primary ? 'btn-primary' : 'btn-outline-primary');
        b.textContent = a.label;
        b.addEventListener('click', () => send({ payload: a.payload, label: a.label + (a.payload?.medicine_name ? ': ' + a.payload.medicine_name : '') }));
        return b;
    }

    function card(c) {
        const el = document.createElement('div');
        el.className = 'mz-bot-card' + (c.type === 'info' ? ' is-info' : '');
        if (c.type === 'medicine') {
            const thumb = document.createElement('a');
            thumb.className = 'mz-bot-thumb';
            thumb.href = url(c.url);
            thumb.setAttribute('aria-hidden', 'true');
            thumb.tabIndex = -1;
            thumb.innerHTML = c.image ? `<img src="${esc(url(c.image))}" alt="">` : '<i class="bi bi-capsule-pill"></i>';
            el.appendChild(thumb);
        }
        const body = document.createElement('div');
        body.className = 'mz-bot-card-body';
        body.innerHTML = `<a class="mz-bot-card-title" href="${esc(url(c.url))}">${esc(c.title)}</a>`
            + (c.badge ? ` <span class="mz-bot-badge">${esc(c.badge)}</span>` : '')
            + (c.rx ? ' <span class="mz-bot-rx" title="Prescription required">Rx</span>' : '')
            + (c.subtitle ? `<div class="mz-bot-card-sub">${esc(c.subtitle)}</div>` : '')
            + (c.price ? `<div class="mz-bot-price">${esc(c.price)}${c.mrp ? ` <s>${esc(c.mrp)}</s>` : ''}`
                + (c.type === 'medicine' && !c.in_stock && !isAdmin ? ' <span class="mz-bot-oos">Out of stock</span>' : '') + '</div>' : '');
        if (c.actions?.length) {
            const row = document.createElement('div');
            row.className = 'mz-bot-actions';
            c.actions.forEach(a => row.appendChild(actionButton(a)));
            body.appendChild(row);
        }
        el.appendChild(body);
        return el;
    }

    /** Renders a bot turn and returns its first element. */
    function renderBot(m) {
        let first = null;
        if (m.text) first = bubble('bot', m.text);
        if (m.cards?.length) {
            const wrap = document.createElement('div');
            wrap.className = 'mz-bot-cards';
            m.cards.forEach(c => wrap.appendChild(card(c)));
            log.appendChild(wrap);
            first = first || wrap;
        }
        return first;
    }

    /** Short replies: scroll to the bottom. Long ones: show where the reply starts so it reads top-down. */
    function reveal(el) {
        if (el && log.scrollHeight - el.offsetTop > log.clientHeight) log.scrollTop = el.offsetTop - 12;
        else scrollDown();
    }

    function setChips(list) {
        chipsBar.innerHTML = '';
        (list || []).forEach(s => {
            let el;
            if (s.href) {
                el = document.createElement('a');
                el.href = url(s.href);
            } else {
                el = document.createElement('button');
                el.type = 'button';
                el.addEventListener('click', () => s.payload ? send({ payload: s.payload, label: s.label })
                                                              : send({ message: s.message || s.label }));
            }
            el.className = 'mz-bot-chip';
            el.textContent = s.label;
            chipsBar.appendChild(el);
        });
        chipsBar.hidden = !chipsBar.children.length;
    }

    function typing(on) {
        let t = log.querySelector('.mz-bot-typing');
        if (on && !t) {
            t = document.createElement('div');
            t.className = 'mz-bot-msg is-bot mz-bot-typing';
            t.setAttribute('aria-label', 'Assistant is typing');
            t.innerHTML = '<span></span><span></span><span></span>';
            log.appendChild(t);
            scrollDown();
        } else if (!on && t) {
            t.remove();
        }
    }

    // ---------------------------------------------------------------- talking to the server
    async function send({ message, payload, label, silent, spoken }) {
        if (busy) return;
        const text = (message || '').trim();
        if (!text && !payload) return;
        busy = true;
        sendBtn.disabled = true;
        if (voice) voice.stopSpeaking();
        if (!silent) bubble('user', text || label || '…');
        setChips([]);
        typing(true);
        try {
            const res = await mzFetch('/api/assistant/chat', {
                method: 'POST',
                body: JSON.stringify({ message: text, payload: payload || null, label: label || null }),
            });
            if (res.status === 401 || res.redirected) { location.href = mzUrl('/login'); return; }
            const data = await res.json();
            typing(false);
            const first = renderBot({ text: data.reply, cards: data.cards });
            setChips(data.suggestions);
            // Asked by voice (or read-aloud is on): answer aloud, like a voice search
            if ((spoken || readAloud()) && !silent && data.reply && first && first.classList.contains('mz-bot-msg')) speak(first, data.reply);
            status.textContent = data.offline ? 'Offline' : 'Online';
            root.classList.toggle('is-offline', !!data.offline);
            if (data.cartCount !== null && data.cartCount !== undefined) {
                if (window.mzSetBadge) mzSetBadge('mzCartCount', data.cartCount);
                document.dispatchEvent(new CustomEvent('mz:cart-changed'));
            }
            if (data.navigate) {
                store.set('mzBotOpen', '1');
                setTimeout(() => { location.href = mzUrl(data.navigate); }, 900);
            }
            reveal(first);
        } catch (e) {
            typing(false);
            bubble('bot', "I couldn't reach the server. Check your connection and try again.");
            scrollDown();
        } finally {
            busy = false;
            sendBtn.disabled = false;
            syncButtons();
        }
    }

    // ---------------------------------------------------------------- voice typing (the mic)
    let stopListening = null;
    function syncButtons() {
        const hasText = input.value.trim().length > 0;
        form.classList.toggle('has-text', hasText || !micBtn || !voice || !voice.canListen());
    }
    function listening(on) {
        root.classList.toggle('is-listening', on);
        micBtn.setAttribute('aria-label', on ? 'Stop listening' : 'Speak your message');
        input.placeholder = on ? 'Listening… speak now' : 'Type or tap the mic…';
    }
    if (micBtn) {
        micBtn.addEventListener('click', () => {
            if (stopListening) { stopListening(); return; }
            if (!voice) return;
            const before = input.value;
            listening(true);
            stopListening = voice.listen({
                prompt: 'Ask MediZon Assistant',
                onInterim: (t) => { input.value = (before ? before + ' ' : '') + t; },
                onResult: (t) => {
                    const text = ((before ? before + ' ' : '') + t).trim();
                    input.value = '';
                    send({ message: text, spoken: true });
                },
                onError: (msg) => { bubble('bot', msg); scrollDown(); },
                onEnd: () => { stopListening = null; listening(false); syncButtons(); },
            });
        });
        input.addEventListener('input', syncButtons);
        syncButtons();
    }

    // ---------------------------------------------------------------- the camera: ask about a medicine by photo
    /** The shopper's photo as their message; the caption becomes the question once the medicine is known. */
    function photoBubble(blob) {
        const el = document.createElement('div');
        el.className = 'mz-bot-msg is-user mz-bot-photo';
        const img = document.createElement('img');
        img.alt = 'Your photo';
        img.src = URL.createObjectURL(blob);
        const caption = document.createElement('span');
        caption.textContent = 'Photo';
        el.append(img, caption);
        log.appendChild(el);
        scrollDown();
        return caption;
    }

    if (camBtn) {
        camBtn.hidden = !photo;
        camBtn.addEventListener('click', async () => {
            if (!photo || busy) return;
            const file = await photo.choose(camBtn);
            if (!file || busy) return;
            busy = true;
            sendBtn.disabled = camBtn.disabled = true;
            if (voice) voice.stopSpeaking();
            if (stopListening) stopListening();
            setChips([]);
            let question = null;
            try {
                const shot = await photo.shrink(file);
                const caption = photoBubble(shot);
                typing(true);
                const { ok, data } = await photo.identify(shot);
                typing(false);
                if (!ok) {
                    bubble('bot', data.message);
                } else if (data.kind === 'prescription') {
                    renderBot({ text: "That looks like a prescription. Upload it and our pharmacist will check it and add its medicines for you.",
                        cards: [{ type: 'info', title: 'Upload prescription', url: '/prescriptions', subtitle: 'Photo or PDF' }] });
                } else if (!data.query) {
                    bubble('bot', "I couldn't read a medicine name in that photo. Try a closer, well-lit photo of the side with the name.");
                } else {
                    question = 'Tell me about ' + data.query;
                    caption.textContent = question;
                }
                scrollDown();
            } catch (e) {
                typing(false);
                bubble('bot', "Couldn't read that photo. Please try again or type the name.");
                scrollDown();
            } finally {
                busy = false;
                sendBtn.disabled = camBtn.disabled = false;
            }
            if (question) send({ message: question, silent: true });   // the photo bubble is already the question
        });
    }

    async function loadHistory() {
        if (loaded) return;
        loaded = true;
        try {
            const res = await fetch(mzUrl('/api/assistant/history'), { credentials: 'same-origin' });
            const data = res.ok ? await res.json() : { messages: [] };
            const messages = data.messages || [];
            messages.forEach(m => m.from === 'user' ? bubble('user', m.text) : renderBot(m));
            const lastBot = [...messages].reverse().find(m => m.from === 'bot');
            setChips(lastBot ? lastBot.suggestions : []);
            scrollDown();
            if (!messages.length) send({ payload: { intent: 'greet' }, silent: true });
        } catch (e) {
            send({ payload: { intent: 'greet' }, silent: true });
        }
    }

    // ---------------------------------------------------------------- open / close
    function open(focus = true) {
        panel.hidden = false;
        requestAnimationFrame(() => root.classList.add('is-open'));
        launcher.setAttribute('aria-expanded', 'true');
        launcher.setAttribute('aria-label', 'Close MediZon assistant');
        teaser.hidden = true;
        store.set('mzBotOpen', '1');
        store.set('mzBotTeased', '1');
        loadHistory().then(scrollDown);
        if (focus) setTimeout(() => input.focus(), 150);
    }

    function close() {
        if (voice) voice.stopSpeaking();
        if (stopListening) stopListening();
        root.classList.remove('is-open');
        launcher.setAttribute('aria-expanded', 'false');
        launcher.setAttribute('aria-label', 'Open MediZon assistant');
        store.del('mzBotOpen');
        setTimeout(() => { if (!root.classList.contains('is-open')) panel.hidden = true; }, 200);
    }

    launcher.addEventListener('click', () => root.classList.contains('is-open') ? close() : open());
    root.querySelector('[data-mz-bot-close]').addEventListener('click', () => { close(); launcher.focus(); });
    root.querySelector('[data-mz-bot-reset]').addEventListener('click', async () => {
        await mzFetch('/api/assistant/reset', { method: 'POST' }).catch(() => {});
        log.innerHTML = '';
        setChips([]);
        send({ payload: { intent: 'greet' }, silent: true });
        input.focus();
    });
    panel.addEventListener('keydown', (e) => { if (e.key === 'Escape') { close(); launcher.focus(); } });

    // ---------------------------------------------------------------- front page on phones and in the app
    // The round chat button only at the top of the front page. Scrolled down, or with a popup open (the location
    // picker), it's the slim tab on the edge as on every other page; back at the top, the round button returns.
    if (root.dataset.front === '1') {
        const phone = window.matchMedia('(max-width: 767.98px)');
        let popup = false;
        const tuck = () => {
            if (root.classList.contains('is-open')) return;          // never moves while the chat is open
            root.classList.toggle('is-tucked', phone.matches && (popup || window.scrollY > 24));
        };
        window.addEventListener('scroll', tuck, { passive: true });
        document.addEventListener('show.bs.modal', () => { popup = true; tuck(); });
        document.addEventListener('hidden.bs.modal', () => { popup = !!document.querySelector('.modal.show'); tuck(); });
        if (phone.addEventListener) phone.addEventListener('change', tuck);
        // After closing the chat, catch up with where the page is now
        [launcher, root.querySelector('[data-mz-bot-close]')].forEach(b => b.addEventListener('click', () => setTimeout(tuck, 250)));
        tuck();
    }

    form.addEventListener('submit', (e) => {
        e.preventDefault();
        const text = input.value;
        input.value = '';
        syncButtons();
        send({ message: text });
    });

    // Buttons elsewhere on the page: <button data-mz-ask="Tell me about Paracetamol">
    document.addEventListener('click', (e) => {
        const trigger = e.target.closest('[data-mz-ask], [data-mz-ask-payload]');
        if (!trigger) return;
        e.preventDefault();
        open(false);
        const payload = trigger.dataset.mzAskPayload ? JSON.parse(trigger.dataset.mzAskPayload) : null;
        const ask = () => payload ? send({ payload, label: trigger.textContent.trim() }) : send({ message: trigger.dataset.mzAsk });
        // let the history load first so the question lands after it
        setTimeout(ask, loaded ? 0 : 400);
    });

    // ---------------------------------------------------------------- first visit in this tab
    if (store.get('mzBotOpen')) {
        open(false);
    } else if (!store.get('mzBotTeased')) {
        teaser.querySelector('.mz-bot-teaser-text').textContent = isAdmin
            ? `Hi${firstName ? ' ' + firstName : ''}! Want a quick summary of what needs your attention?`
            : `Hi${firstName ? ' ' + firstName : ''}! Need help finding a medicine or setting a reminder?`;
        setTimeout(() => { if (!root.classList.contains('is-open')) teaser.hidden = false; }, 1500);
        teaser.querySelector('.mz-bot-teaser-text').addEventListener('click', () => open());
        teaser.querySelector('.mz-bot-teaser-close').addEventListener('click', () => {
            teaser.hidden = true;
            store.set('mzBotTeased', '1');
        });
    }
})();
