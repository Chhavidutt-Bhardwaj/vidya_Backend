/*
 * Vidya app UI interactions, shared by every signed-in page. Progressive enhancement only: every page
 * still works without this file (plain links and forms, validated on the server).
 *
 *  - Top progress bar while the next page loads (link clicks and form submits).
 *  - Submit buttons show a spinner and cannot be pressed twice.
 *  - Filter forms ([data-vd-autosubmit]) apply on select change and after typing stops in search.
 *  - The results area ([data-vd-results]) dims with a shimmer while filters apply.
 *  - Table rows with data-href open on click (links and buttons inside the row keep their own action).
 *  - Flash messages close by themselves (success) or on their close button.
 *  - KPI numbers count up once (skipped when the user prefers reduced motion).
 *  - [data-vd-copy] buttons copy a value to the clipboard.
 *  - Forms marked novalidate show the browser's field checks inline before posting.
 *  - The first field of an opened dialog gets focus.
 *  - [data-vd-confirm="#dialog"] buttons check their form's fields first and open the confirmation dialog only
 *    when they are valid (the dialog holds the real submit button).
 *
 * No data is stored or sent from here; no inline styles are written (strict Content-Security-Policy:
 * only classes are toggled, plus the CSSOM width of the progress bar).
 */
(function () {
    'use strict';

    var reduceMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    // ---------------------------------------------------------------- progress bar
    var bar = document.createElement('div');
    bar.className = 'vd-progress';
    bar.setAttribute('aria-hidden', 'true');
    var barFill = document.createElement('div');
    barFill.className = 'vd-progress-fill';
    bar.appendChild(barFill);
    document.body.appendChild(bar);

    var timer = null;
    function startProgress() {
        var width = 8;
        bar.classList.add('is-active');
        barFill.style.width = width + '%';
        window.clearInterval(timer);
        timer = window.setInterval(function () {
            width = width + (90 - width) * 0.08;
            barFill.style.width = width.toFixed(1) + '%';
        }, 120);
        document.body.setAttribute('aria-busy', 'true');
    }
    function stopProgress() {
        window.clearInterval(timer);
        bar.classList.remove('is-active');
        barFill.style.width = '0%';
        document.body.removeAttribute('aria-busy');
    }
    // Back/forward cache restores the old page: never leave it looking busy.
    window.addEventListener('pageshow', function () {
        stopProgress();
        document.querySelectorAll('.is-loading').forEach(function (el) { el.classList.remove('is-loading'); });
        document.querySelectorAll('button[data-vd-busy]').forEach(restoreButton);
        document.querySelectorAll('form[data-vd-autosubmit] [disabled]').forEach(function (field) { field.disabled = false; });
    });

    function isPlainNavigation(event, link) {
        if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey ||
            event.shiftKey || event.altKey) {
            return false;
        }
        if (!link.href || link.target === '_blank' || link.hasAttribute('download') ||
            link.getAttribute('href').charAt(0) === '#' || link.hasAttribute('data-bs-toggle')) {
            return false;
        }
        return link.origin === window.location.origin;
    }

    document.addEventListener('click', function (event) {
        var link = event.target.closest('a[href]');
        if (link && isPlainNavigation(event, link)) {
            startProgress();
        }
    });

    // ---------------------------------------------------------------- busy submit buttons
    function busyButton(button) {
        if (!button || button.hasAttribute('data-vd-busy')) {
            return;
        }
        button.setAttribute('data-vd-busy', button.innerHTML);
        button.disabled = true;
        button.classList.add('is-busy');
        var label = button.getAttribute('data-loading-text') || button.textContent.trim();
        button.textContent = '';
        var spinner = document.createElement('span');
        spinner.className = 'spinner-border spinner-border-sm me-2';
        spinner.setAttribute('aria-hidden', 'true');
        button.appendChild(spinner);
        button.appendChild(document.createTextNode(label));
    }
    function restoreButton(button) {
        var html = button.getAttribute('data-vd-busy');
        if (html !== null) {
            button.innerHTML = html;
            button.removeAttribute('data-vd-busy');
            button.disabled = false;
            button.classList.remove('is-busy');
        }
    }

    document.addEventListener('submit', function (event) {
        var form = event.target;
        if (form.hasAttribute('novalidate') && form.hasAttribute('data-vd-validate') && !form.checkValidity()) {
            event.preventDefault();
            form.classList.add('was-validated');
            var firstInvalid = form.querySelector(':invalid');
            if (firstInvalid) {
                firstInvalid.focus();
            }
            return;
        }
        if (event.defaultPrevented) {
            return;
        }
        // GET filter forms: leave empty fields out of the URL (?status=ACTIVE, not ?q=&status=ACTIVE&board=).
        if (form.hasAttribute('data-vd-autosubmit') && (form.method || 'get').toLowerCase() === 'get') {
            form.querySelectorAll('input[name], select[name]').forEach(function (field) {
                if (field.value === '') {
                    field.disabled = true;
                }
            });
        }
        var submitter = event.submitter || form.querySelector('button[type="submit"]');
        busyButton(submitter);
        startProgress();
        var results = document.querySelector('[data-vd-results]');
        if (results && form.hasAttribute('data-vd-autosubmit')) {
            results.classList.add('is-loading');
        }
    });

    // ---------------------------------------------------------------- filter forms
    document.querySelectorAll('form[data-vd-autosubmit]').forEach(function (form) {
        function submit() {
            if (typeof form.requestSubmit === 'function') {
                form.requestSubmit();
            } else {
                form.submit();
            }
        }
        form.querySelectorAll('select').forEach(function (select) {
            select.addEventListener('change', submit);
        });
        var search = form.querySelector('input[type="search"]');
        if (search) {
            var initial = search.value;
            var debounce = null;
            search.addEventListener('input', function () {
                window.clearTimeout(debounce);
                var value = search.value.trim();
                if (value === initial.trim() || (value.length > 0 && value.length < 2)) {
                    return;
                }
                debounce = window.setTimeout(submit, 450);
            });
            // Keep the caret at the end after the page reloads with the search applied.
            if (search.hasAttribute('data-vd-focus') && initial) {
                search.focus();
                search.setSelectionRange(initial.length, initial.length);
            }
        }
    });

    // ---------------------------------------------------------------- clickable rows
    document.addEventListener('click', function (event) {
        var row = event.target.closest('tr[data-href]');
        if (!row || event.target.closest('a, button, input, select, textarea, label, form')) {
            return;
        }
        if (window.getSelection && String(window.getSelection()).length > 0) {
            return; // the user is selecting text, not opening the row
        }
        var href = row.getAttribute('data-href');
        if (href && href.charAt(0) === '/' && href.charAt(1) !== '/') {
            startProgress();
            window.location.assign(href);
        }
    });

    // ---------------------------------------------------------------- flash messages
    document.querySelectorAll('[data-flash]').forEach(function (flash) {
        var close = document.createElement('button');
        close.type = 'button';
        close.className = 'btn-close btn-close-sm vd-flash-close';
        close.setAttribute('aria-label', 'Dismiss message');
        close.addEventListener('click', function () { dismiss(flash); });
        flash.appendChild(close);
        flash.classList.add('vd-flash-in');
        if (flash.getAttribute('data-flash') === 'success') {
            window.setTimeout(function () { dismiss(flash); }, 6000);
        }
    });
    function dismiss(flash) {
        flash.classList.add('vd-flash-out');
        window.setTimeout(function () { flash.remove(); }, 250);
    }

    // ---------------------------------------------------------------- KPI count-up
    if (!reduceMotion) {
        document.querySelectorAll('[data-vd-count]').forEach(function (el) {
            var target = parseInt(el.getAttribute('data-vd-count'), 10);
            if (!isFinite(target) || target <= 0) {
                return;
            }
            var start = null;
            var duration = Math.min(900, 300 + target * 20);
            el.textContent = '0';
            function step(now) {
                if (start === null) {
                    start = now;
                }
                var t = Math.min(1, (now - start) / duration);
                var eased = 1 - Math.pow(1 - t, 3);
                el.textContent = Math.round(target * eased).toLocaleString('en-IN');
                if (t < 1) {
                    window.requestAnimationFrame(step);
                }
            }
            window.requestAnimationFrame(step);
        });
    }

    // ---------------------------------------------------------------- copy buttons
    document.addEventListener('click', function (event) {
        var button = event.target.closest('[data-vd-copy]');
        if (!button || !navigator.clipboard) {
            return;
        }
        event.preventDefault();
        navigator.clipboard.writeText(button.getAttribute('data-vd-copy')).then(function () {
            button.classList.add('is-copied');
            var label = button.getAttribute('aria-label');
            button.setAttribute('aria-label', 'Copied');
            window.setTimeout(function () {
                button.classList.remove('is-copied');
                button.setAttribute('aria-label', label);
            }, 1500);
        });
    });

    // ---------------------------------------------------------------- dialogs
    document.addEventListener('shown.bs.modal', function (event) {
        var field = event.target.querySelector('textarea, input:not([type="hidden"]), select');
        if (field) {
            field.focus();
        }
    });
    document.addEventListener('click', function (event) {
        var button = event.target.closest('[data-vd-confirm]');
        if (!button || !window.bootstrap) {
            return;
        }
        var form = button.form;
        if (form && form.hasAttribute('data-vd-validate') && !form.checkValidity()) {
            form.classList.add('was-validated');
            var firstInvalid = form.querySelector(':invalid');
            if (firstInvalid) {
                firstInvalid.focus();
            }
            return;
        }
        var dialog = document.querySelector(button.getAttribute('data-vd-confirm'));
        if (dialog) {
            window.bootstrap.Modal.getOrCreateInstance(dialog).show();
        }
    });
    document.addEventListener('hidden.bs.modal', function (event) {
        var form = event.target.querySelector('form');
        if (form) {
            form.classList.remove('was-validated');
        }
    });
})();
