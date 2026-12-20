/* Search by camera, for the search bar and the chat (window.mzPhoto).
   choose(button): asks "Take photo" or "Upload from device" in a small menu by the button. Taking a photo opens the
   phone's camera, or on a computer a live view of its webcam with a shutter button. In the Android app its own sheet
   (camera, gallery, files) asks instead. shrink(): a phone photo is several MB; it goes up as a JPEG of at most
   1600px. identify(): POST /api/search/photo, which says which medicine it shows and finds it in the catalogue.
   status(): a small notice at the top of the screen while it reads the photo, or when it couldn't. */
(function () {
    const MAX_SIDE = 1600;
    const MAX_BYTES = 5 * 1024 * 1024;
    const esc = (s) => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    const meta = (name) => document.querySelector(`meta[name="${name}"]`)?.content;

    /** A file input: the camera when capture is set (phones), else the device's photos and files. Null when cancelled. */
    function pick(capture) {
        return new Promise((resolve) => {
            const input = document.createElement('input');
            input.type = 'file';
            input.accept = 'image/*';
            if (capture) input.setAttribute('capture', 'environment');    // the back camera
            input.hidden = true;
            let done = false;
            const finish = (file) => { if (done) return; done = true; input.remove(); resolve(file || null); };
            input.addEventListener('change', () => finish(input.files && input.files[0]));
            input.addEventListener('cancel', () => finish(null));
            document.body.appendChild(input);
            input.click();
        });
    }

    /** A JPEG no larger than MAX_SIDE; the original when the browser can't decode it (it's sent as it is). */
    async function shrink(file) {
        try {
            const img = await load(file);
            const scale = Math.min(1, MAX_SIDE / Math.max(img.width, img.height));
            if (scale === 1 && file.size <= 1024 * 1024 && /^image\/(jpeg|png|webp)$/.test(file.type)) return file;
            const canvas = document.createElement('canvas');
            canvas.width = Math.round(img.width * scale);
            canvas.height = Math.round(img.height * scale);
            canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height);
            if (img.close) img.close();
            const blob = await new Promise(r => canvas.toBlob(r, 'image/jpeg', 0.85));
            return blob || file;
        } catch (e) {
            return file;
        }
    }

    function load(file) {
        if (window.createImageBitmap) return createImageBitmap(file, { imageOrientation: 'from-image' }).catch(() => viaImg(file));
        return viaImg(file);
    }
    function viaImg(file) {
        return new Promise((resolve, reject) => {
            const url = URL.createObjectURL(file);
            const img = new Image();
            img.onload = () => { URL.revokeObjectURL(url); resolve(img); };
            img.onerror = (e) => { URL.revokeObjectURL(url); reject(e); };
            img.src = url;
        });
    }

    /**
     * Which medicine the photo shows. Resolves { ok, data }: data has kind (medicine, prescription, other), name,
     * query (empty when nothing readable), found and medicines; when not ok, data.message says why.
     */
    async function identify(photo) {
        if (photo.size > MAX_BYTES) return { ok: false, data: { message: 'That photo is too large. Please try a smaller one.' } };
        const form = new FormData();
        form.append('photo', photo, photo.name || 'photo.jpg');
        const headers = { Accept: 'application/json' };
        const header = meta('_csrf_header'), token = meta('_csrf');
        if (header && token) headers[header] = token;
        try {
            const res = await fetch(mzUrl('api/search/photo'), { method: 'POST', body: form, headers, credentials: 'same-origin' });
            const data = await res.json().catch(() => ({}));
            if (!res.ok && !data.message) data.message = "Couldn't read that photo. Please try again or type the name.";
            return { ok: res.ok, data };
        } catch (e) {
            return { ok: false, data: { message: "Couldn't reach MediZon. Check your connection and try again." } };
        }
    }

    // ---------------------------------------------------------------- take a photo or upload one
    const inApp = !!window.MediZonApp;
    const phone = () => window.matchMedia('(pointer: coarse)').matches;
    let closeMenu = null;

    /** Asks how to get the photo, by the button pressed. Resolves with the photo, or null when cancelled. */
    function choose(anchor) {
        if (inApp) return pick(false);        // the app's sheet: camera, gallery or files
        if (closeMenu) { closeMenu(null); return Promise.resolve(null); }    // the button again: closes the menu
        return new Promise((resolve) => {
            const menu = document.createElement('div');
            menu.className = 'mz-photo-menu';
            menu.setAttribute('role', 'menu');
            menu.innerHTML = `
                <button type="button" role="menuitem" data-take><i class="bi bi-camera-fill" aria-hidden="true"></i> Take photo</button>
                <button type="button" role="menuitem" data-upload><i class="bi bi-image" aria-hidden="true"></i> Upload from device</button>`;
            document.body.appendChild(menu);
            place(menu, anchor);

            const close = (result) => {
                if (closeMenu !== close) return;
                closeMenu = null;
                menu.remove();
                document.removeEventListener('pointerdown', outside, true);
                document.removeEventListener('keydown', onKey, true);
                window.removeEventListener('resize', cancel);
                if (result !== undefined) resolve(result);
            };
            const cancel = () => close(null);
            const outside = (e) => { if (!menu.contains(e.target) && !(anchor && anchor.contains(e.target))) close(null); };
            const onKey = (e) => { if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); close(null); anchor && anchor.focus(); } };
            closeMenu = close;
            document.addEventListener('pointerdown', outside, true);
            document.addEventListener('keydown', onKey, true);
            window.addEventListener('resize', cancel);

            // The file picker must open in the same tap, so these run straight from the click
            menu.querySelector('[data-take]').addEventListener('click', () => {
                close(undefined);
                if (phone() || !(navigator.mediaDevices && navigator.mediaDevices.getUserMedia)) pick(true).then(resolve);
                else webcam().then(resolve);
            });
            menu.querySelector('[data-upload]').addEventListener('click', () => { close(undefined); pick(false).then(resolve); });
            menu.querySelector('button').focus();
        });
    }

    /** Under the button, or above it when there's no room below (the chat's box is at the bottom of the screen). */
    function place(menu, anchor) {
        const r = anchor ? anchor.getBoundingClientRect() : { left: innerWidth / 2, right: innerWidth / 2, top: 80, bottom: 80 };
        const w = menu.offsetWidth, h = menu.offsetHeight, gap = 6;
        const left = Math.max(8, Math.min(r.right - w, innerWidth - w - 8));
        const below = r.bottom + gap + h <= innerHeight - 8;
        menu.style.left = left + 'px';
        menu.style.top = (below ? r.bottom + gap : Math.max(8, r.top - gap - h)) + 'px';
    }

    /** A computer's webcam, live, with a shutter. Resolves with the photo, or null when closed or not allowed. */
    function webcam() {
        return new Promise((resolve) => {
            const view = document.createElement('div');
            view.className = 'mz-cam';
            view.setAttribute('role', 'dialog');
            view.setAttribute('aria-modal', 'true');
            view.setAttribute('aria-label', 'Take a photo of the medicine');
            view.innerHTML = `
                <button type="button" class="mz-cam-close" aria-label="Close camera"><i class="bi bi-x-lg"></i></button>
                <video class="mz-cam-video" autoplay playsinline muted></video>
                <p class="mz-cam-hint">Hold the strip or box up to the camera, name side facing it</p>
                <button type="button" class="mz-cam-shutter" aria-label="Take photo" disabled></button>`;
            document.body.appendChild(view);
            const video = view.querySelector('video');
            const shutter = view.querySelector('.mz-cam-shutter');
            let stream = null, done = false;

            const finish = (file, message) => {
                if (done) return;
                done = true;
                if (stream) stream.getTracks().forEach(t => t.stop());
                document.removeEventListener('keydown', onKey, true);
                view.remove();
                if (message) status(message, { ms: 6000 });
                resolve(file || null);
            };
            const onKey = (e) => { if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); finish(null); } };
            document.addEventListener('keydown', onKey, true);
            view.querySelector('.mz-cam-close').addEventListener('click', () => finish(null));
            shutter.addEventListener('click', () => {
                const canvas = document.createElement('canvas');
                canvas.width = video.videoWidth;
                canvas.height = video.videoHeight;
                canvas.getContext('2d').drawImage(video, 0, 0);
                canvas.toBlob((blob) => finish(blob ? new File([blob], 'photo.jpg', { type: 'image/jpeg' }) : null), 'image/jpeg', 0.9);
            });

            navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment', width: { ideal: 1920 }, height: { ideal: 1080 } }, audio: false })
                .then((s) => {
                    if (done) { s.getTracks().forEach(t => t.stop()); return; }
                    stream = s;
                    video.srcObject = s;
                    video.addEventListener('loadedmetadata', () => { shutter.disabled = false; shutter.focus(); }, { once: true });
                })
                .catch((e) => finish(null, e && e.name === 'NotAllowedError'
                    ? 'Allow the camera for this site, or choose Upload from device.'
                    : "Couldn't find a camera. Choose Upload from device instead."));
        });
    }

    // ---------------------------------------------------------------- the notice at the top of the screen
    let box = null, hideTimer = null;
    /** text: plain; busy: shows a spinner; html: a trusted extra (a link); ms: hides itself after. null hides it. */
    function status(text, { busy = false, html = '', ms = 0 } = {}) {
        clearTimeout(hideTimer);
        if (!box) {
            box = document.createElement('div');
            box.className = 'mz-photo-status';
            box.setAttribute('role', 'status');
            box.setAttribute('aria-live', 'polite');
            document.body.appendChild(box);
        }
        if (!text) { box.hidden = true; return; }
        box.innerHTML = (busy ? '<span class="spinner-border spinner-border-sm" aria-hidden="true"></span> ' : '')
            + `<span>${esc(text)}</span>` + (html ? ' ' + html : '');
        box.hidden = false;
        if (ms) hideTimer = setTimeout(() => { box.hidden = true; }, ms);
    }

    window.mzPhoto = { choose, pick, shrink, identify, status };
})();
