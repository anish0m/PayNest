// PayNest home page shell: guards the page, loads the current user into
// the linked card, and wires up logout.
(function () {
    if (!document.getElementById('card-holder')) return; // not the app page

    if (!api.isLoggedIn()) { location.replace('/index.html'); return; }

    function renderUser(user) {
        window.currentUser = user;
        const full = user.firstName + ' ' + user.lastName;
        document.getElementById('card-holder').textContent = full;
        document.getElementById('admin-link').classList.toggle('d-none', user.role !== 'ADMIN');
    }

    window.renderUser = renderUser; // profile.js re-renders after a save

    document.getElementById('logout-btn').addEventListener('click', auth.logout);

    api.get('/users/me')
        .then(renderUser)
        .catch(function (err) { if (err.status !== 401) ui.error(err.message); });
})();
