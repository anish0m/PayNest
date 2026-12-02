// PayNest home page shell: guards the page, loads the current user into
// the navbar, profile box and linked card, and wires up logout.
(function () {
    const avatar = document.getElementById('user-avatar');
    if (!avatar) return; // not the app page

    if (!api.isLoggedIn()) { location.replace('/index.html'); return; }

    function initials(user) {
        const f = (user.firstName || '').trim().charAt(0);
        const l = (user.lastName || '').trim().charAt(0);
        return ((f + l) || (user.email || '?').charAt(0)).toUpperCase();
    }

    function renderUser(user) {
        window.currentUser = user;
        [avatar, document.getElementById('nav-avatar')].forEach(function (el) {
            el.textContent = '';
            if (user.image) {
                const img = document.createElement('img');
                img.src = user.image;
                img.alt = '';
                img.addEventListener('error', function () { el.textContent = initials(user); });
                el.appendChild(img);
            } else {
                el.textContent = initials(user);
            }
        });
        const full = user.firstName + ' ' + user.lastName;
        document.getElementById('user-name').textContent = full;
        const handle = user.username.startsWith('@') ? user.username : '@' + user.username;
        document.getElementById('user-handle').textContent = handle;
        document.getElementById('nav-handle').textContent = handle;
        document.getElementById('user-email').textContent = user.email;
        document.getElementById('card-holder').textContent = full;
        document.getElementById('admin-link').classList.toggle('d-none', user.role !== 'ADMIN');
        rememberToggleGap();
    }

    // The login page puts its theme toggle at this same spot, so save how far
    // it sits from the right edge (it depends on the username's width).
    function rememberToggleGap() {
        const toggle = document.querySelector('.dash-nav [data-theme-toggle]');
        const bar = toggle.closest('.dash-main');
        const gap = bar.getBoundingClientRect().right - parseFloat(getComputedStyle(bar).paddingRight)
            - toggle.getBoundingClientRect().right;
        try { localStorage.setItem('paynest.toggleGap', String(Math.round(gap))); } catch (e) { /* ignore */ }
    }

    window.renderUser = renderUser; // profile.js re-renders after a save

    document.getElementById('logout-btn').addEventListener('click', auth.logout);

    api.get('/users/me')
        .then(renderUser)
        .catch(function (err) { if (err.status !== 401) ui.error(err.message); });
})();
