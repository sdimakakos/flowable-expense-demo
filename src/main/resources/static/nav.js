/*
 * Side menu shared by every page: <script src="/nav.js" defer></script>.
 * A full-height rail on the left: icons only; on hover or keyboard focus it widens over the page to show labels.
 * At the bottom: the language picker, who is signed in with a Log out icon, and a pin button that keeps the menu
 * open and moves the page aside. Language and pin are remembered in this browser.
 * Links marked admin are shown to managers only; SecurityConfig refuses those pages to anyone else anyway.
 * Language: the menu owns the choice (localStorage "lang") and announces a change with the window event
 * "app-language" (detail: the code); index.html listens to it and translates the page.
 */
(function () {
  const items = [
    { href: '/', label: { en: 'Expenses', el: 'Έξοδα' }, icon: 'M4 5h16v14H4z M4 9h16 M8 13h4 M8 16h6' },
    { href: '/builder.html', admin: true, label: { en: 'Form builder', el: 'Σχεδίαση φορμών' },
      icon: 'M5 4h14v16H5z M8 8h8 M8 12h8 M8 16h5' },
    { href: '/modeler.html', admin: true, label: { en: 'Process modeller', el: 'Σχεδίαση διαδικασιών' },
      icon: 'M3 9h5v6H3z M16 9h5v6h-5z M8 12h8 M12 4v4 M12 16v4' },
  ];
  const labels = {
    pin: { en: 'Keep menu open', el: 'Μόνιμα ανοιχτό μενού' },
    unpin: { en: 'Collapse menu', el: 'Σύμπτυξη μενού' },
    logout: { en: 'Log out', el: 'Αποσύνδεση' },
    signedInAs: { en: 'Signed in as', el: 'Συνδεδεμένος ως' },
    language: { en: 'Language', el: 'Γλώσσα' },
    EMPLOYEE: { en: 'Employee', el: 'Υπάλληλος' },
    MANAGER: { en: 'Manager', el: 'Διευθυντής' },
  };
  const icons = {
    pin: 'M9 4h6 M10 4v6l-3 4h10l-3-4V4 M12 14v6',   // filled when pinned
    logout: 'M10 4H5v16h5 M14 8l4 4-4 4 M18 12H9',
    language: 'M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18 M3 12h18 M12 3c-3 3-3 15 0 18 M12 3c3 3 3 15 0 18',
  };
  const languages = { en: 'English', el: 'Ελληνικά' };
  const PIN_KEY = 'sidenavPinned';
  const LANG_KEY = 'lang';

  const css = `
    html.has-sidenav body { padding-left: 72px !important; }
    html.has-sidenav.sidenav-pinned body { padding-left: 232px !important; }
    .sidenav { position: fixed; left: 0; top: 0; bottom: 0; z-index: 1050; box-sizing: border-box;
      display: flex; flex-direction: column; gap: 4px; padding: 12px 8px; background: #212529;
      box-shadow: 2px 0 12px rgba(0,0,0,.2); font: 14px/1.2 system-ui, sans-serif; overflow-y: auto; overflow-x: hidden; }
    .sidenav .item { display: flex; align-items: center; gap: 10px; min-height: 40px; width: 40px; padding: 0 8px;
      flex: none; box-sizing: border-box; overflow: hidden; white-space: nowrap; border-radius: 10px;
      color: #ced4da; text-decoration: none; transition: width .15s ease, background .15s; }
    .sidenav:hover .item, .sidenav:focus-within .item, .sidenav-pinned .sidenav .item { width: 200px; }
    .sidenav button.item { border: 0; background: none; font: inherit; text-align: left; cursor: pointer; }
    .sidenav a.item:hover, .sidenav a.item:focus, .sidenav button.item:hover, .sidenav button.item:focus {
      background: #343a40; color: #fff; outline: none; }
    .sidenav a.active { background: #0d6efd; color: #fff; }
    .sidenav svg { flex: none; width: 24px; height: 24px; fill: none; stroke: currentColor;
      stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round; }
    .sidenav-pinned .sidenav .pin svg { fill: currentColor; }
    .sidenav .sep { height: 1px; margin: 4px 6px; background: #495057; flex: none; }
    .sidenav .bottom { margin-top: auto; display: flex; flex-direction: column; gap: 4px; }
    .sidenav .user { min-height: 48px; cursor: default; padding-right: 4px; }
    .sidenav .user .icon-btn { flex: none; margin-left: auto; width: 32px; height: 32px; padding: 4px; border: 0;
      border-radius: 8px; background: none; color: #ced4da; cursor: pointer; }
    .sidenav .user .icon-btn:hover, .sidenav .user .icon-btn:focus { background: #343a40; color: #fff; outline: none; }
    .sidenav .lang select { flex: 1; min-width: 0; padding: 4px 6px; border: 1px solid #495057; border-radius: 6px;
      background: #2b3035; color: #fff; font: inherit; }
    .sidenav .avatar { flex: none; width: 24px; height: 24px; border-radius: 50%; background: #495057; color: #fff;
      display: flex; align-items: center; justify-content: center; font-size: 12px; font-weight: 600; text-transform: uppercase; }
    .sidenav .who { display: flex; flex-direction: column; min-width: 0; }
    .sidenav .who b { color: #fff; overflow: hidden; text-overflow: ellipsis; }
    .sidenav .who small { color: #adb5bd; font-size: 12px; overflow: hidden; text-overflow: ellipsis; }
    @media print { .sidenav { display: none; } html.has-sidenav body { padding-left: 0 !important; } }
  `;

  // Saved choice, else the browser's language, else English (best effort: storage can be blocked)
  function loadLanguage() {
    try {
      const saved = localStorage.getItem(LANG_KEY);
      if (saved && languages[saved]) return saved;
    } catch (e) {}
    const browser = (navigator.language || 'en').slice(0, 2);
    return languages[browser] ? browser : 'en';
  }

  let currentLang = loadLanguage();

  function lang() {
    return currentLang;
  }

  function setLanguage(code) {
    currentLang = code;
    try { localStorage.setItem(LANG_KEY, code); } catch (e) {}
    window.dispatchEvent(new CustomEvent('app-language', { detail: code }));
  }

  function text(label) {
    return label[lang()] || label.en;
  }

  function isCurrent(href) {
    const path = location.pathname;
    return href === '/' ? path === '/' || path === '/index.html' : path === href;
  }

  // Best effort: storage can be blocked
  function loadPinned() {
    try { return localStorage.getItem(PIN_KEY) === 'true'; } catch (e) { return false; }
  }

  function setPinned(pinned) {
    document.documentElement.classList.toggle('sidenav-pinned', pinned);
    try { localStorage.setItem(PIN_KEY, String(pinned)); } catch (e) {}
    // Pages that size things to the window (the modeller's canvas) re-measure on resize
    setTimeout(() => window.dispatchEvent(new Event('resize')), 200);
  }

  function isPinned() {
    return document.documentElement.classList.contains('sidenav-pinned');
  }

  // Spring Security puts the CSRF token in this cookie (SecurityConfig); the logout POST must send it back
  function csrfToken() {
    const m = document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/);
    return m ? decodeURIComponent(m[1]) : '';
  }

  async function logout() {
    await fetch('/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrfToken() } });
    window.location.href = '/login?logout';
  }

  function el(tag, className, label, icon) {
    const node = document.createElement(tag);
    node.className = className;
    if (label) {
      node.title = label;
      node.innerHTML = `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${icon}"/></svg><span></span>`;
      node.querySelector('span').textContent = label;
    }
    return node;
  }

  function render(nav, me) {
    const isManager = !!me && me.roles.includes('MANAGER');
    const shown = items.filter(i => !i.admin || isManager);
    nav.innerHTML = '';

    shown.forEach((item, n) => {
      if (n > 0 && item.admin && !shown[n - 1].admin) nav.appendChild(el('div', 'sep'));
      const a = el('a', 'item', text(item.label), item.icon);
      a.href = item.href;
      if (isCurrent(item.href)) { a.classList.add('active'); a.setAttribute('aria-current', 'page'); }
      nav.appendChild(a);
    });

    const bottom = el('div', 'bottom');

    const langRow = el('label', 'item lang', text(labels.language), icons.language);
    const select = document.createElement('select');
    select.setAttribute('aria-label', text(labels.language));
    Object.entries(languages).forEach(([code, name]) => select.add(new Option(name, code, false, code === lang())));
    select.addEventListener('change', () => { setLanguage(select.value); render(nav, me); nav.querySelector('.lang select').focus(); });
    langRow.querySelector('span').replaceWith(select);
    bottom.appendChild(langRow);

    if (me) {
      const roles = me.roles.map(r => labels[r] ? text(labels[r]) : r).join(', ');
      const user = el('div', 'item user');
      user.title = `${text(labels.signedInAs)} ${me.username} (${roles})`;
      user.innerHTML = '<span class="avatar" aria-hidden="true"></span><span class="who"><b></b><small></small></span>';
      user.querySelector('.avatar').textContent = me.username.charAt(0);
      user.querySelector('b').textContent = me.username;
      user.querySelector('small').textContent = roles;

      const out = document.createElement('button');
      out.type = 'button';
      out.className = 'icon-btn';
      out.title = text(labels.logout);
      out.setAttribute('aria-label', text(labels.logout));
      out.innerHTML = `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${icons.logout}"/></svg>`;
      out.addEventListener('click', logout);
      user.appendChild(out);
      bottom.appendChild(user);
    }
    bottom.appendChild(el('div', 'sep'));

    const pin = el('button', 'item pin', text(isPinned() ? labels.unpin : labels.pin), icons.pin);
    pin.type = 'button';
    pin.setAttribute('aria-pressed', String(isPinned()));
    pin.addEventListener('click', () => {
      setPinned(!isPinned());
      render(nav, me);
      nav.querySelector('.pin').focus();
    });
    bottom.appendChild(pin);
    nav.appendChild(bottom);
  }

  async function start() {
    const style = document.createElement('style');
    style.textContent = css;
    document.head.appendChild(style);

    const nav = document.createElement('nav');
    nav.className = 'sidenav';
    nav.setAttribute('aria-label', 'Main');
    document.body.appendChild(nav);
    document.documentElement.classList.add('has-sidenav');
    document.documentElement.classList.toggle('sidenav-pinned', loadPinned());

    let me = null;
    render(nav, me);
    try {
      const res = await fetch('/me', { headers: { Accept: 'application/json' } });
      if (res.ok) me = await res.json();
    } catch (e) { /* offline or logged out: keep the links everyone has */ }
    render(nav, me);
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
