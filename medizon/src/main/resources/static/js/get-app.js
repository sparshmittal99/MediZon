/*
 * "Get the app" (fragments/layout.html): offered once per browser, the first time someone opens MediZon on the web.
 * Phones get a sheet from the bottom; computers a card in the corner with a QR code to scan. iPhones and iPads are
 * skipped: the app is Android only. The page never adds this inside the app itself.
 */
(function () {
    'use strict';
    var KEY = 'mz-getapp-shown';
    var box = document.getElementById('mzGetApp');
    if (!box) return;

    var ua = navigator.userAgent || '';
    var ios = /iPhone|iPad|iPod/i.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
    if (ios) return;

    // Once only: without storage it would come back on every page, so then it never shows.
    try {
        if (localStorage.getItem(KEY)) return;
    } catch (e) {
        return;
    }

    var phone = window.matchMedia('(max-width: 767.98px)');
    var android = /Android/i.test(ua);
    var lastFocus = null;

    function busy() {
        // Not over something the visitor is already doing.
        return document.querySelector('.modal.show, .offcanvas.show, .mz-bot.is-open') !== null;
    }

    function open() {
        if (busy()) { setTimeout(open, 4000); return; }
        try { localStorage.setItem(KEY, String(Date.now())); } catch (e) { /* shown anyway, this once */ }
        // A computer can't install an APK: show the QR code to scan with the phone.
        if (!android) {
            var img = box.querySelector('.mz-getapp-qr img');
            if (img && img.dataset.src) img.src = img.dataset.src;
            box.classList.add('has-qr');
        }
        box.hidden = false;
        box.classList.toggle('is-sheet', phone.matches);
        // Next frame, so the slide-in transition runs.
        requestAnimationFrame(function () {
            requestAnimationFrame(function () { box.classList.add('is-open'); });
        });
        if (phone.matches) {
            lastFocus = document.activeElement;
            document.documentElement.classList.add('mz-getapp-lock');
            var go = box.querySelector('[data-mz-getapp-download]');
            if (go) go.focus({ preventScroll: true });
        }
        document.addEventListener('keydown', onKey);
    }

    function close() {
        if (!box.classList.contains('is-open')) return;
        box.classList.remove('is-open');
        document.documentElement.classList.remove('mz-getapp-lock');
        document.removeEventListener('keydown', onKey);
        setTimeout(function () { box.hidden = true; }, 320);
        if (lastFocus && typeof lastFocus.focus === 'function') lastFocus.focus({ preventScroll: true });
    }

    function onKey(e) {
        if (e.key === 'Escape') close();
    }

    box.addEventListener('click', function (e) {
        if (e.target.closest('[data-mz-getapp-close]')) close();
        else if (e.target.closest('[data-mz-getapp-download]')) setTimeout(close, 600);   // the download has started
    });

    // Let the page settle first, like a store's "Get the app" prompt.
    function start() { setTimeout(open, 1500); }
    if (document.readyState === 'complete') start();
    else window.addEventListener('load', start);
})();
