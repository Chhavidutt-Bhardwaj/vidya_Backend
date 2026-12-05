/*
 * Login page behaviour:
 *  - show/hide password
 *  - client-side check before submit (the server validates again)
 *  - prevent double submit
 */
(function () {
    'use strict';

    var form = document.getElementById('loginForm');
    if (!form) {
        return;
    }

    var password = document.getElementById('password');
    var toggle = document.getElementById('passwordToggle');
    var submit = document.getElementById('loginSubmit');

    if (toggle && password) {
        toggle.addEventListener('click', function () {
            var show = password.type === 'password';
            password.type = show ? 'text' : 'password';
            toggle.textContent = show ? 'Hide' : 'Show';
            toggle.setAttribute('aria-label', show ? 'Hide password' : 'Show password');
        });
    }

    // Server-side error messages stay until the user edits the field.
    form.querySelectorAll('.form-control').forEach(function (input) {
        input.addEventListener('input', function () {
            input.classList.remove('is-invalid');
        });
    });

    form.addEventListener('submit', function (event) {
        // Hide server messages; show only the client ones for fields that fail now.
        form.classList.add('vd-validated');
        form.querySelectorAll('.invalid-feedback:not([data-client-error])').forEach(function (el) {
            el.classList.add('d-none');
        });

        var valid = true;
        form.querySelectorAll('.form-control').forEach(function (input) {
            var ok = input.checkValidity() && input.value.trim() !== '';
            input.classList.toggle('is-invalid', !ok);
            if (!ok) {
                valid = false;
            }
        });

        if (!valid) {
            event.preventDefault();
            form.querySelector('.is-invalid').focus();
            return;
        }

        submit.disabled = true;
        submit.textContent = 'Signing in…';
    });
})();
