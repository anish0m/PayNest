// Transactions table (GET /transfers/wallets/{walletId}, newest first).
// Row shape: {id, type: TRANSFER|DEPOSIT, amount, createdAt, direction: IN|OUT,
// counterpartyWalletId (null for deposits), status (null for deposits)}.
(function () {
    const body = document.getElementById('tx-rows');
    if (!body) return;

    const STATUS = {
        COMPLETED: 'text-bg-success', PENDING: 'text-bg-warning', FAILED: 'text-bg-danger'
    };

    function cell(text, cls) {
        const td = document.createElement('td');
        if (cls) td.className = cls;
        td.textContent = text;
        return td;
    }

    function message(text) {
        body.replaceChildren();
        const tr = document.createElement('tr');
        const td = cell(text, 'text-body-secondary small text-center py-4');
        td.colSpan = 6;
        tr.appendChild(td);
        body.appendChild(tr);
    }

    function row(t) {
        const tr = document.createElement('tr');
        const deposit = t.type === 'DEPOSIT';
        const incoming = t.direction === 'IN';
        const when = t.createdAt ? new Date(t.createdAt) : null;

        tr.appendChild(cell(deposit ? 'Deposit'
            : (t.counterpartyWalletId != null ? 'Wallet #' + t.counterpartyWalletId : '—'), 'fw-semibold'));
        tr.appendChild(cell('—', 'text-body-secondary'));
        tr.appendChild(cell(when ? when.toLocaleDateString(undefined, { day: '2-digit', month: 'short', year: 'numeric' }) : '—'));
        tr.appendChild(cell(when ? when.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' }) : '—'));
        tr.appendChild(cell((incoming ? '+' : '−') + '$' + ui.formatMoney(t.amount),
            'text-end fw-semibold ' + (incoming ? 'text-success' : 'text-danger')));

        const st = document.createElement('td');
        st.className = 'text-end';
        if (t.status) {
            const b = document.createElement('span');
            b.className = 'badge ' + (STATUS[t.status] || 'text-bg-secondary');
            b.textContent = t.status.charAt(0) + t.status.slice(1).toLowerCase();
            st.appendChild(b);
        } else {
            st.textContent = '—';
            st.classList.add('text-body-secondary');
        }
        tr.appendChild(st);
        return tr;
    }

    // Rows already shown, so a refresh can tell which incoming transfers are new.
    // null until the first load: existing history never triggers a toast.
    let seen = null;
    let seenWallet = null;

    function announceIncoming(items, walletId) {
        if (seenWallet !== walletId) { seen = null; seenWallet = walletId; }
        const fresh = seen ? items.filter(function (t) { return !seen.has(t.id); }) : [];
        seen = seen || new Set();
        items.forEach(function (t) { seen.add(t.id); });
        fresh.filter(function (t) { return t.type === 'TRANSFER' && t.direction === 'IN'; })
            .reverse() // oldest first
            .forEach(function (t) {
                ui.success('Received $' + ui.formatMoney(t.amount)
                    + (t.counterpartyWalletId != null ? ' from Wallet #' + t.counterpartyWalletId : '') + '.');
            });
    }

    function loadHistory(walletId) {
        if (walletId == null) return;
        return api.get('/transfers/wallets/' + encodeURIComponent(walletId) + '?size=10')
            .then(function (page) {
                const items = (page && page.content) || [];
                announceIncoming(items, walletId);
                if (!items.length) return message('No transactions yet.');
                body.replaceChildren.apply(body, items.map(row));
            })
            .catch(function (err) {
                if (err.status === 401) return;
                message('Couldn\'t load transactions. Reload the page to try again.');
            });
    }

    window.loadHistory = loadHistory;
})();
