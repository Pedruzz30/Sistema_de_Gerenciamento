/* StockOS — SPA shell: management views, with isolated preview environments.
 * Keep the authenticated sidebar/header alive, reuse DOM per route,
 * and never evaluate scripts fetched from an HTML response.
 * Authentication, login and unknown routes retain traditional navigation.
 */
(() => {
  'use strict';

  const ROUTES = {
    dashboard: { href: '/dashboard.html', script: '/js/dashboard.js', css: '/css/dashboard-refinement.css', bodyClass: 'dashboard-page' },
    estoque: { href: '/estoque.html', script: '/js/estoque.js', css: '/css/estoque-refinement.css', bodyClass: 'estoque-page' },
    cardapio: { href: '/cardapio.html', script: '/js/cardapio.js', css: '/css/cardapio-refinement.css', bodyClass: 'cardapio-page' },
    fornecedores: { href: '/fornecedores.html', script: '/js/fornecedores.js', css: '/css/fornecedores-refinement.css', bodyClass: 'fornecedores-page' },
    notas: { href: '/notas.html', script: '/js/notas.js', css: '/css/notas-refinement.css', bodyClass: 'notas-page' },
    caixas: { href: '/caixas.html', script: '/js/caixas.js', css: '/css/caixas-refinement.css', bodyClass: 'caixas-page' },
    comandas: { href: '/comandas.html', script: '/js/comandas.js', css: '/css/comandas-refinement.css', bodyClass: 'comandas-page' },
    cotacoes: { href: '/cotacoes.html', script: '/js/cotacoes.js', css: '/css/cotacoes-refinement.css', bodyClass: 'cotacoes-page' },
    funcionarios: { href: '/funcionarios.html', script: '/js/funcionarios.js', css: '/css/funcionarios-refinement.css', bodyClass: 'funcionarios-page' },
    logs: { href: '/logs.html', script: '/js/logs.js', css: '/css/logs-refinement.css', bodyClass: 'logs-page' },
  };

  // Preview keeps its two databases but shares a document across management
  // routes. The cash variant is fixed for the lifetime of a document; explicit
  // links to the other cash variant still use a native navigation.
  const unifiedPreview = window.StockOSUnifiedPreview;
  const completePreview = unifiedPreview ? unifiedPreview.cashMode === 'complete' : location.pathname.startsWith('/caixa-completo/');
  const allowedRoutes = Object.keys(ROUTES).filter(route =>
    unifiedPreview || (completePreview ? ['caixas', 'comandas'].includes(route) :
      !(window.STOCKOS_PREVIEW && route === 'comandas')));

  function routeHref(route) {
    const prefix = unifiedPreview ? (route === 'comandas' || (route === 'caixas' && completePreview) ? '/caixa-completo' : '') : (completePreview ? '/caixa-completo' : '');
    return prefix + ROUTES[route].href;
  }

  function routeFromUrl(href) {
    let url;
    try { url = new URL(href, location.href); } catch { return null; }
    if (url.origin !== location.origin) return null;
    if (unifiedPreview && completePreview && /^\/caixa-completo\/?$/.test(url.pathname)) return 'caixas';
    if (unifiedPreview && /^\/comandas-demo(?:\.html)?\/?$/.test(url.pathname)) return 'comandas';
    const full = url.pathname.startsWith('/caixa-completo/');
    if (!unifiedPreview && completePreview && !full) return null;
    const path = full ? url.pathname.slice('/caixa-completo'.length) : url.pathname;
    const match = /^\/(dashboard|estoque|cardapio|fornecedores|notas|caixas|comandas|cotacoes|funcionarios|logs)(?:\.html)?\/?$/.exec(path);
    if (!match || !allowedRoutes.includes(match[1])) return null;
    const route = match[1];
    if (unifiedPreview) {
      if (full && !['caixas','comandas'].includes(route)) return null;
      if (route === 'caixas' && full !== completePreview) return null;
    } else if (full !== completePreview) return null;
    return route;
  }

  let active = routeFromUrl(location.href);
  if (!active || !document.querySelector('.app > .main.page') ||
      !document.querySelector('.app > .sidebar')) return;

  const main = document.querySelector('.app > .main.page');
  const header = main.querySelector('.topbar.header');
  if (!header) return;
  const pages = new Map();
  const loading = new Map();
  const preparing = new Map();
  const stylesLoading = new Map();
  let navigationId = 0;
  let pendingNavigation = null;
  let lastNavigation = null;
  let intentTimer = null;
  const hintedAssets = new Set();

  function permitted(route) {
    if (!allowedRoutes.includes(route)) return false;
    if (typeof usuario !== 'undefined' && usuario.viaPin &&
        route !== 'caixas' && route !== 'comandas') return false;
    if (typeof PERMISSOES_POR_PAGINA !== 'undefined' &&
        typeof temAlgumaPermissao === 'function') {
      const required = PERMISSOES_POR_PAGINA[route];
      if (required && !temAlgumaPermissao(required)) return false;
    }
    return true;
  }

  function clearPending() {
    if (!pendingNavigation) return;
    clearTimeout(pendingNavigation.timer);
    pendingNavigation.progress?.remove();
    pendingNavigation = null;
    main.removeAttribute('aria-busy');
  }

  function cancelNavigation() {
    ++navigationId;
    clearPending();
  }

  // Immediate accessibility feedback; a delayed, layout-independent visual
  // indicator avoids flashing on cache hits. No animation blocks rendering.
  function beginPending(id) {
    clearPending();
    main.setAttribute('aria-busy', 'true');
    const pending = {id, timer: null, progress: null};
    pendingNavigation = pending;
    pending.timer = setTimeout(() => {
      if (pendingNavigation !== pending) return;
      const progress = document.createElement('progress');
      progress.setAttribute('aria-label', 'Carregando módulo');
      progress.dataset.stockosSpaProgress = 'true';
      progress.style.cssText = 'position:fixed;inset:0 0 auto;width:100%;height:3px;margin:0;z-index:1000;accent-color:var(--accent,#64748b);pointer-events:none';
      document.body.appendChild(progress);
      pending.progress = progress;
    }, 120);
  }

  function canPrefetch() {
    const connection = window.navigator?.connection;
    return !document.hidden && !connection?.saveData &&
      !['slow-2g', '2g', '3g'].includes(connection?.effectiveType) &&
      window.navigator?.onLine !== false;
  }

  function removeHint(src) {
    document.querySelectorAll('link[data-stockos-spa-prefetch]').forEach(link => {
      if (new URL(link.href, location.href).pathname === src) link.remove();
    });
    hintedAssets.delete(src);
  }

  function hintAsset(src, kind) {
    if (hintedAssets.has(src)) return;
    const existing = Array.from(document.querySelectorAll('script[src], link[href]'))
      .some(el => new URL(el.src || el.href, location.href).pathname === src);
    if (existing) return;
    const link = document.createElement('link');
    link.rel = 'prefetch';
    link.as = kind;
    link.href = src;
    link.dataset.stockosSpaPrefetch = 'true';
    link.onerror = () => { hintedAssets.delete(src); link.remove(); };
    hintedAssets.add(src);
    document.head.appendChild(link);
  }

  // Only static files are prefetched; never execute an inactive controller
  // or prefetch operational API data. HTML preparation is shared with clicks.
  function prefetchRoute(route) {
    if (!route || route === active || !permitted(route) || !canPrefetch() || pendingNavigation) return;
    const spec = ROUTES[route];
    if (window.StockOsDesignReview?.mode !== 'original') hintAsset(spec.css, 'style');
    if (route === 'comandas') hintAsset('/css/comandas-print.css', 'style');
    if (!window.StockOSPages?.[route]) hintAsset(spec.script, 'script');
    if (route === 'caixas') {
      if (!window.StockOSCodigoBarras) hintAsset('/js/codigo-barras.js', 'script');
      if (!window.StockOSPDV) hintAsset('/js/pdv.js', 'script');
    }
    if (window.StockOsPreview?.mode === 'mock') {
      const extra = {notas: '/js/preview-notes.js', cardapio: '/js/preview-cardapio.js', caixas: '/js/preview-pdv.js'}[route];
      if (extra && !(route === 'caixas' && completePreview)) hintAsset(extra, 'script');
    }
    void prepare(route).catch(() => {});
  }

  function queueIntent(event) {
    const link = event.target?.closest?.('a[href]');
    if (!link) return;
    if (event.type === 'pointerover' && link.contains(event.relatedTarget)) return;
    clearTimeout(intentTimer);
    const route = routeFromUrl(link.href);
    if (route && route !== active && permitted(route)) {
      intentTimer = setTimeout(() => prefetchRoute(route), 100);
    }
  }

  function warmOneRoute() {
    // One idle candidate per document; no eager download of the whole app.
    if (typeof window.requestIdleCallback !== 'function') return;
    window.requestIdleCallback(() => {
      if (!canPrefetch() || pendingNavigation) return;
      const next = (unifiedPreview ? ['comandas','caixas','estoque','dashboard'] : ['caixas','comandas','estoque','dashboard'])
        .find(route => route !== active && permitted(route) && !pages.has(route) && !preparing.has(route));
      if (next) prefetchRoute(next);
    });
  }

  function locateVisibleParts() {
    return {
      left: header.querySelector('.topbar-left'),
      right: header.querySelector('.topbar-right'),
      content: main.querySelector('.main-body.content')
    };
  }

  function rememberCurrent() {
    const parts = locateVisibleParts();
    const entry = pages.get(active) || {
      title: document.title,
      ...parts
    };
    // Include dialogs created dynamically (e.g. PDV configuration).
    entry.modals = Array.from(document.body.children).filter(el =>
      el.classList && el.classList.contains('modal-overlay'));
    entry.scrollY = window.scrollY;
    pages.set(active, entry);
    return entry;
  }

  function loadStyle(src, route) {
    if (stylesLoading.has(src)) return stylesLoading.get(src);
    const existing = Array.from(document.querySelectorAll('link[rel="stylesheet"]'))
      .some(link => new URL(link.href, location.href).pathname === src);
    if (existing) { removeHint(src); return Promise.resolve(); }
    const link = document.createElement('link');
    link.rel = 'stylesheet';
    link.href = src;
    link.dataset.stockosSpaStylesheet = route;
    if (unifiedPreview && /-refinement\.css$/.test(src)) link.setAttribute('data-stockos-'+route+'-refinement','true');
    const pending = new Promise((resolve, reject) => {
      link.onload = () => { removeHint(src); resolve(); };
      link.onerror = () => reject(new Error('CSS indisponível: ' + src));
      document.head.appendChild(link);
    }).catch(error => {
      stylesLoading.delete(src);
      link.remove();
      throw error;
    });
    stylesLoading.set(src, pending);
    return pending;
  }

  function ensureStyles(route) {
    const spec = ROUTES[route];
    const tasks = [];
    if (route === 'comandas') tasks.push(loadStyle('/css/comandas-print.css', route));
    if (window.StockOsDesignReview?.mode !== 'original') tasks.push(loadStyle(spec.css, route));
    return Promise.all(tasks);
  }

  // Every route is a standalone HTML page as well as a SPA view.
  // Preload demo API shims before the route controller executes.
  function loadScript(src) {
    if (loading.has(src)) return loading.get(src);
    const script = document.createElement('script');
    script.src = src;
    script.async = false;
    const promise = new Promise((resolve,reject) => {
      script.onload = () => { removeHint(src); resolve(); };
      script.onerror = () => reject(new Error('Script indisponível: '+src));
      document.body.appendChild(script);
    }).catch(error => {
      loading.delete(src);
      script.remove();
      throw error;
    });
    loading.set(src,promise);
    return promise;
  }

  async function ensureScript(route) {
    if (window.StockOsPreview && window.StockOsPreview.mode === 'mock') {
      const demo = {
        notas: '/js/preview-notes.js',
        cardapio: '/js/preview-cardapio.js',
        caixas: '/js/preview-pdv.js'
      };
      if (demo[route] && !(route === 'caixas' && completePreview)) await loadScript(demo[route]);
    }
    if (!window.StockOSPages || !window.StockOSPages[route]) {
      await loadScript(ROUTES[route].script);
    }
    if (route === 'caixas' && !window.StockOSCodigoBarras) {
      await loadScript('/js/codigo-barras.js');
    }
    if (route === 'caixas' && !window.StockOSPDV) {
      await loadScript('/js/pdv.js');
    }
    if (!window.StockOSPages || !window.StockOSPages[route]) {
      throw new Error('Módulo de tela não iniciou: ' + route);
    }
  }

  // Prepara a próxima tela antes de trocar o conteúdo visível.
  async function prepare(route) {
    if (pages.has(route)) return pages.get(route);
    // Hover prefetch and a quick click must share the same request.
    if (preparing.has(route)) return preparing.get(route);
    const pending = (async () => {
    if (pages.has(route)) return pages.get(route);
    const spec = ROUTES[route];
    const response = await fetch(routeHref(route), {
      headers: { Accept: 'text/html' },
      credentials: 'same-origin'
    });
    if (response.url && routeFromUrl(response.url) !== route) {
      throw new Error('Redirecionamento para outro ambiente ou sessão');
    }
    if (!response.ok) throw new Error('Página indisponível (' + response.status + ')');
    if (!(response.headers.get('content-type') || '').includes('text/html')) {
      throw new Error('Resposta não é HTML: ' + route);
    }
    const doc = new DOMParser().parseFromString(await response.text(), 'text/html');
    const container = doc.querySelector('.app > .main.page');
    const topbar = container && container.querySelector('.topbar.header');
    const content = container && container.querySelector('.main-body.content');
    const left = topbar && topbar.querySelector('.topbar-left');
    const right = topbar && topbar.querySelector('.topbar-right');
    if (!container || !left || !right || !content ||
        !doc.body.classList.contains(spec.bodyClass)) {
      throw new Error('HTML inesperado; navegação tradicional é necessária');
    }
    const entry = {
      title: doc.title,
      left, right, content,
      modals: Array.from(doc.body.children).filter(el =>
        el.classList && el.classList.contains('modal-overlay')),
      scrollY: 0
    };
    pages.set(route, entry);
    return entry;
    })().finally(() => preparing.delete(route));
    preparing.set(route, pending);
    return pending;
  }

  function clearOpenOverlays() {
    document.body.classList.remove('sidebar-open');
    document.querySelectorAll('.modal-overlay.open, .sidebar-overlay.open')
      .forEach(el => el.classList.remove('open'));
    document.getElementById('stockos-preview-pdv')?.remove();
    const sidebar = document.querySelector('.app > .sidebar');
    if (sidebar) sidebar.classList.remove('open');
    const toggle = header.querySelector('.sidebar-toggle');
    if (toggle) toggle.setAttribute('aria-expanded', 'false');
  }

  // Exibe a tela preparada, mantendo a estrutura compartilhada da aplicação.
  function render(route, entry) {
    const previous = pages.get(active);
    const visible = locateVisibleParts();
    if (!previous || !visible.left || !visible.right || !visible.content) {
      throw new Error('Shell do StockOS indisponível');
    }

    clearOpenOverlays();
    // Dispose route-local visualizations before caching/detaching their DOM.
    if (active === 'caixas') window.StockOSPDV?.deactivate?.();
    const previousLifecycle=window.StockOSPages && window.StockOSPages[active];
    if(typeof previousLifecycle?.deactivate==='function')previousLifecycle.deactivate();

    // Keep the original header element and its mobile sidebar toggle alive.
    visible.left.replaceWith(entry.left);
    visible.right.replaceWith(entry.right);
    visible.content.replaceWith(entry.content);
    for (const modal of previous.modals) modal.remove();
    for (const modal of entry.modals) document.body.appendChild(modal);

    document.body.classList.remove('dashboard-page', 'estoque-page', 'cardapio-page', 'fornecedores-page', 'notas-page', 'caixas-page', 'comandas-page', 'cotacoes-page', 'funcionarios-page', 'logs-page');
    document.body.classList.add(ROUTES[route].bodyClass);
    document.title = entry.title;
    active = route;
    if (unifiedPreview) window.StockOSCompletePreview?.sync?.();

    // Navigation and user session belong to shared.js and remain mounted.
    if (typeof updateSidebarActivePage === 'function') updateSidebarActivePage();
    else if (typeof renderSidebar === 'function') renderSidebar();
    // Session/user card is persistent; no need to rewrite it on each route.
    if (typeof aplicarIconesEstaticos === 'function') {
      aplicarIconesEstaticos(main);
    }
    for (const modal of entry.modals) {
      modal.querySelectorAll('.modal').forEach(el => {
        el.setAttribute('role', 'dialog');
        el.setAttribute('aria-modal', 'true');
      });
    }

    // Short, non-blocking transition, with no displacement or forced reflow.
    if (entry.content.animate && !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
      entry.content.animate([{opacity: 0.97}, {opacity: 1}], {duration: 120, easing: 'ease-out'});
    }

    const lifecycle = window.StockOSPages && window.StockOSPages[route];
    if (lifecycle && typeof lifecycle.activate === 'function') lifecycle.activate();
    // PDV is an additional module within Caixas and depends on its helpers.
    if (route === 'caixas' && window.StockOSPDV) window.StockOSPDV.activate();
    // Preview-only behaviour: notes disclaimer and fake checkout are mounted
    // after the new document's content becomes visible.
    if (!(route === 'caixas' && completePreview) && window.StockOSPreviewHooks && typeof window.StockOSPreviewHooks[route] === 'function') {
      window.StockOSPreviewHooks[route]();
    }
    if (lifecycle && typeof lifecycle.mount === 'function') {
      Promise.resolve(lifecycle.mount()).catch(error =>
        console.error('StockOS: erro ao iniciar '+route, error));
    }
  }

  function fallback(href) {
    // Missing page, auth failure, or an unexpected DOM structure:
    // keep legacy navigation fully functional instead of showing a blank view.
    window.location.assign(href);
  }

  function mayLeave() {
    if (window.StockOSPages?.[active]?.canDeactivate?.() === false ||
        (active === 'caixas' && document.getElementById('modal-pdv')?.classList.contains('open'))) {
      if (typeof showToast === 'function') showToast('Conclua a operação ou feche o PDV antes de trocar de tela.', 'info');
      return false;
    }
    return true;
  }

  // Coordena a navegação SPA e o histórico do navegador; rotas não suportadas usam navegação tradicional.
  async function navigate(href, mode = 'push') {
    const target = routeFromUrl(href);
    if (target && unifiedPreview) {
      const url = new URL(href, location.href);
      href = routeHref(target) + url.search + url.hash;
    }
    if (!target) { cancelNavigation(); return fallback(href); }
    if (target === active) {
      cancelNavigation(); // invalidate a stale in-flight navigation (Back/Forward race)
      return;
    }

    if (!mayLeave()) {
      cancelNavigation();
      // A blocked Back/Forward must keep the URL consistent with the visible DOM.
      if (mode === 'pop') history.pushState({ stockosSpa: true }, '', routeHref(active));
      return;
    }
    // Enforce the same page permissions on client transitions; Spring remains
    // authoritative on every API call and on full HTML navigation.
    if (!permitted(target)) { cancelNavigation(); return fallback(href); }

    const id = ++navigationId;
    const start = performance.now();
    const cached = pages.has(target);
    beginPending(id);
    // Do not close in-progress forms until the destination is ready.
    try {
      const [next] = await Promise.all([
        prepare(target), ensureStyles(target), ensureScript(target)
      ]);
      if (id !== navigationId) return;
      if (!mayLeave()) {
        if (mode === 'pop') history.pushState({ stockosSpa: true }, '', routeHref(active));
        return;
      }
      rememberCurrent();
      // Lifecycle initialization checks paginaAtual() (location.pathname).
      // Update the URL *before* mounting the new page.
      if (mode === 'push') history.pushState({ stockosSpa: true }, '', href);
      render(target, next);
      window.scrollTo(0, mode === 'pop' ? next.scrollY || 0 : 0);
      lastNavigation = { route: target, cached, shellMs: Math.round(performance.now() - start) };
    } catch (error) {
      if (id !== navigationId) return;
      console.warn('StockOS: SPA indisponível, usando navegação tradicional', error);
      fallback(href);
    } finally {
      if (pendingNavigation?.id === id) clearPending();
    }
  }

  function init() {
    if (!document.querySelector('#nav-items')) return;
    rememberCurrent();

    document.addEventListener('click', event => {
      if (event.defaultPrevented || event.button !== 0 ||
          event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
      const target = event.target;
      const link = target && target.closest && target.closest('a[href]');
      if (!link || link.hasAttribute('download') ||
          (link.target && link.target !== '_self')) return;
      const route = routeFromUrl(link.href);
      if (!route) {
        cancelNavigation(); // Cancel any pending SPA transition before native navigation.
        return;
      }
      if (route === active) {
        cancelNavigation();
        // Same-page links with a different query may carry an operational
        // context (e.g. low-stock filter or POS handoff); keep native semantics.
        const destination = new URL(link.href, location.href);
        const current = new URL(location.href);
        if (link.href === location.href || (unifiedPreview &&
            destination.search === current.search && destination.hash === current.hash)) event.preventDefault();
        return;
      }
      event.preventDefault();
      void navigate(link.href);
    });

    window.addEventListener('popstate', () => {
      const route = routeFromUrl(location.href);
      if (!route) return window.location.reload();
      void navigate(location.href, 'pop');
    });

    // Respect mouse, keyboard and touch without speculative downloads for
    // every link crossed by a pointer.
    document.addEventListener('pointerover', queueIntent, { passive: true });
    document.addEventListener('focusin', queueIntent);
    document.addEventListener('pointerout', event => {
      const link = event.target?.closest?.('a[href]');
      if (link && !link.contains(event.relatedTarget)) clearTimeout(intentTimer);
    }, { passive: true });
    document.addEventListener('focusout', event => {
      if (event.target?.closest?.('a[href]')) clearTimeout(intentTimer);
    });
    // Wait for initial page resources before warming a single permitted view.
    if (document.readyState === 'complete') warmOneRoute();
    else window.addEventListener('load', warmOneRoute, {once: true});

    window.StockOSSPA = {
      routes: allowedRoutes.slice(),
      current: () => active,
      lastNavigation: () => lastNavigation ? {...lastNavigation} : null,
      navigate
    };
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init, { once: true });
  } else {
    init();
  }
})();
