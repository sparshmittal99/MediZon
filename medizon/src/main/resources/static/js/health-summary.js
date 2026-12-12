// Monthly health summary (/health-summary): flipping the switch saves straight away, like any settings switch; the
// day, time and people below are saved with "Save changes". While it's off they stay editable but look dimmed.
(function () {
    'use strict';
    const form = document.querySelector('[data-mz-hs-form]');
    const toggle = document.querySelector('[data-mz-hs-toggle]');
    if (!form || !toggle) return;
    toggle.addEventListener('change', () => {
        document.querySelectorAll('.mz-hs-options').forEach(f => f.classList.toggle('is-off', !toggle.checked));
        // Turning it on with nobody picked would be refused: pick everyone first
        if (toggle.checked && !form.querySelector('input[name="members"]:checked')) {
            form.querySelectorAll('input[name="members"]').forEach(c => { c.checked = true; });
        }
        if (form.requestSubmit) form.requestSubmit(); else form.submit();
    });
})();
