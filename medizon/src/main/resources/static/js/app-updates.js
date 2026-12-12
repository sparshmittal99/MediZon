// Admin > App updates: sends the APK as the raw request body (not a form upload, which stops at 5 MB) with progress,
// then reloads to show what's out now. AppReleaseController answers JSON: { message } or { error }.
(function () {
    'use strict';
    var form = document.querySelector('[data-mz-app-update]');
    if (!form) return;
    var fileInput = form.querySelector('#apkFile');
    var progress = form.querySelector('[data-mz-app-update-progress]');
    var bar = progress.querySelector('.progress-bar');
    var result = form.querySelector('[data-mz-app-update-result]');
    var button = form.querySelector('button[type="submit"]');
    var csrfToken = document.querySelector('meta[name="_csrf"]');
    var csrfHeader = document.querySelector('meta[name="_csrf_header"]');

    function show(kind, text) {
        result.className = 'alert small alert-' + kind;
        result.textContent = text;
    }

    form.addEventListener('submit', function (e) {
        e.preventDefault();
        var file = fileInput.files && fileInput.files[0];
        if (!file) { show('warning', 'Choose the APK file first.'); return; }
        if (!/\.apk$/i.test(file.name)) { show('warning', 'That isn’t an APK file.'); return; }

        var url = form.getAttribute('action') + '?notes=' + encodeURIComponent(form.querySelector('#apkNotes').value)
            + '&required=' + (form.querySelector('#apkRequired').checked ? 'true' : 'false');
        var xhr = new XMLHttpRequest();
        xhr.open('POST', url);
        xhr.setRequestHeader('Content-Type', 'application/vnd.android.package-archive');
        if (csrfToken && csrfHeader) xhr.setRequestHeader(csrfHeader.content, csrfToken.content);
        xhr.upload.onprogress = function (ev) {
            if (ev.lengthComputable) bar.style.width = Math.round(ev.loaded * 100 / ev.total) + '%';
        };
        xhr.onload = function () {
            var body = {};
            try { body = JSON.parse(xhr.responseText); } catch (ignored) { }
            if (xhr.status >= 200 && xhr.status < 300) {
                show('success', body.message || 'Published.');
                setTimeout(function () { window.location.reload(); }, 1500);
            } else {
                show('danger', body.error || 'The upload failed (' + xhr.status + '). Try again.');
                done();
            }
        };
        xhr.onerror = function () { show('danger', 'The upload failed. Check the connection and try again.'); done(); };
        button.disabled = true;
        progress.classList.remove('d-none');
        bar.style.width = '0%';
        result.className = 'alert d-none small';
        xhr.send(file);
    });

    function done() {
        button.disabled = false;
        progress.classList.add('d-none');
    }
})();
