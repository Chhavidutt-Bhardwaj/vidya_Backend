/*
 * Vidya app shell: collapse / expand the desktop sidebar.
 * (The tablet/mobile off-canvas sidebar and the profile dropdown use Bootstrap's own data attributes.)
 *
 * Only a display preference is kept in localStorage. No tokens, user data or permissions are stored
 * in the browser; the menu itself is built on the server.
 */
(function () {
    'use strict';

    var STORAGE_KEY = 'vidya.sidebarCollapsed';
    var body = document.body;
    var button = document.querySelector('[data-vd-sidebar-collapse]');

    function apply(collapsed) {
        body.classList.toggle('vd-sidebar-collapsed', collapsed);
        if (button) {
            button.setAttribute('aria-expanded', String(!collapsed));
            button.setAttribute('aria-label', collapsed ? 'Expand sidebar' : 'Collapse sidebar');
        }
    }

    function stored() {
        try {
            return window.localStorage.getItem(STORAGE_KEY) === '1';
        } catch (e) {
            return false; // storage blocked: just start expanded
        }
    }

    apply(stored());

    if (button) {
        button.addEventListener('click', function () {
            var collapsed = !body.classList.contains('vd-sidebar-collapsed');
            apply(collapsed);
            try {
                window.localStorage.setItem(STORAGE_KEY, collapsed ? '1' : '0');
            } catch (e) {
                // ignore
            }
        });
    }
})();
