(function() {
  if (window.__openbuaCursor) return;
  const CURSOR_IMG = "data:image/png;base64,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";
  const STYLE_ID = 'openbua-cursor-styles';
  const ROOT_ID = 'openbua-cursor-root';

  class OpenBuaCursor {
    constructor() {
      this.x = Math.round((window.innerWidth || 400) * 0.56);
      this.y = Math.round((window.innerHeight || 700) * 0.44);
      this.root = null;
      this.fxLayer = null;
      this.pointerWrap = null;
      this.cursorImg = null;
      this.badgeEl = null;
      this.badgeTimer = null;
      this.idleTimer = null;
      this.rafId = null;
    }

    ensureStyles() {
      if (document.getElementById(STYLE_ID)) return;
      const style = document.createElement('style');
      style.id = STYLE_ID;
      style.textContent = `
        @keyframes openbuaRippleOuter {
          0% { opacity: 0.92; transform: translate(-50%, -50%) scale(0.35); }
          55% { opacity: 0.55; transform: translate(-50%, -50%) scale(1.65); }
          100% { opacity: 0; transform: translate(-50%, -50%) scale(2.45); }
        }
        @keyframes openbuaRippleInner {
          0% { opacity: 0.95; transform: translate(-50%, -50%) scale(0.2); }
          100% { opacity: 0; transform: translate(-50%, -50%) scale(1.45); }
        }
        @keyframes openbuaScrollChevronDown {
          0% { opacity: 0; transform: translate(-50%, -10px) scale(0.8); }
          35% { opacity: 0.95; transform: translate(-50%, 0px) scale(1); }
          100% { opacity: 0; transform: translate(-50%, 24px) scale(0.9); }
        }
        @keyframes openbuaScrollChevronUp {
          0% { opacity: 0; transform: translate(-50%, 10px) scale(0.8); }
          35% { opacity: 0.95; transform: translate(-50%, 0px) scale(1); }
          100% { opacity: 0; transform: translate(-50%, -24px) scale(0.9); }
        }
        @keyframes openbuaScanSweep {
          0% { opacity: 0; transform: translateY(-20%); }
          30% { opacity: 0.45; }
          100% { opacity: 0; transform: translateY(100vh); }
        }
      `;
      (document.head || document.documentElement).appendChild(style);
    }

    ensureMounted() {
      if (!document.documentElement && !document.body) return false;
      this.ensureStyles();
      if (this.root && this.root.isConnected) return true;
      const old = document.getElementById(ROOT_ID);
      if (old) old.remove();

      const root = document.createElement('div');
      root.id = ROOT_ID;
      root.setAttribute('data-openbua-cursor', 'true');
      root.setAttribute('aria-hidden', 'true');
      root.style.cssText = 'position:fixed;inset:0;pointer-events:none;z-index:2147483647;overflow:hidden;contain:layout style;';

      const fxLayer = document.createElement('div');
      fxLayer.style.cssText = 'position:absolute;inset:0;pointer-events:none;overflow:hidden;';

      const pointerWrap = document.createElement('div');
      pointerWrap.style.cssText =
        'position:fixed;left:0;top:0;transform:translate3d(' + this.x + 'px,' + this.y + 'px,0);' +
        'opacity:0;pointer-events:none;will-change:transform,opacity;' +
        'transition:opacity 200ms cubic-bezier(0.22,1,0.36,1);';

      const img = document.createElement('img');
      img.src = CURSOR_IMG;
      img.alt = 'OpenBUA';
      img.style.cssText =
        'display:block;width:30px;height:30px;margin-left:-4px;margin-top:-3px;' +
        'filter:drop-shadow(0 4px 10px rgba(0,0,0,0.42));transform-origin:4px 3px;' +
        'will-change:transform;transition:transform 130ms cubic-bezier(0.22,1,0.36,1);';

      const badge = document.createElement('div');
      badge.style.cssText =
        'position:absolute;left:24px;top:18px;max-width:210px;overflow:hidden;text-overflow:ellipsis;' +
        'padding:3px 10px;border-radius:999px;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;' +
        'font-size:11px;font-weight:600;letter-spacing:-0.01em;line-height:1.35;white-space:nowrap;' +
        'color:#f8fafc;background:rgba(12,18,32,0.9);border:1px solid rgba(56,189,248,0.55);' +
        'box-shadow:0 6px 18px rgba(0,0,0,0.35),0 0 12px rgba(56,189,248,0.28);' +
        'opacity:0;transform:translateY(4px) scale(0.92);' +
        'transition:opacity 160ms ease,transform 180ms cubic-bezier(0.22,1,0.36,1);';

      pointerWrap.appendChild(img);
      pointerWrap.appendChild(badge);
      root.appendChild(fxLayer);
      root.appendChild(pointerWrap);
      (document.documentElement || document.body).appendChild(root);

      this.root = root;
      this.fxLayer = fxLayer;
      this.pointerWrap = pointerWrap;
      this.cursorImg = img;
      this.badgeEl = badge;
      return true;
    }

    show() {
      if (!this.ensureMounted()) return;
      const host = document.documentElement || document.body;
      if (host && host.lastElementChild !== this.root) {
        try { host.appendChild(this.root); } catch (e) {}
      }
      this.pointerWrap.style.opacity = '1';
      clearTimeout(this.idleTimer);
      this.idleTimer = setTimeout(() => this.hide(), 5500);
    }

    hide() {
      clearTimeout(this.idleTimer);
      if (this.pointerWrap) this.pointerWrap.style.opacity = '0';
      this.clearBadge();
    }

    setHidden(hidden) {
      if (this.root) this.root.style.visibility = hidden ? 'hidden' : 'visible';
    }

    showBadge(label, accent) {
      if (!this.ensureMounted()) return;
      const color = accent || '#38bdf8';
      clearTimeout(this.badgeTimer);
      this.badgeEl.textContent = ('OpenBUA · ' + String(label || 'Acting')).slice(0, 52);
      this.badgeEl.style.borderColor = color + '88';
      this.badgeEl.style.boxShadow = '0 6px 18px rgba(0,0,0,0.35), 0 0 12px ' + color + '44';
      this.badgeEl.style.opacity = '1';
      this.badgeEl.style.transform = 'translateY(0) scale(1)';
      this.badgeTimer = setTimeout(() => this.clearBadge(), 1700);
    }

    clearBadge() {
      clearTimeout(this.badgeTimer);
      if (this.badgeEl) {
        this.badgeEl.style.opacity = '0';
        this.badgeEl.style.transform = 'translateY(4px) scale(0.92)';
      }
    }

    moveTo(tx, ty, durationMs) {
      if (!this.ensureMounted()) return;
      this.show();
      const vw = window.innerWidth || 400;
      const vh = window.innerHeight || 700;
      const endX = Math.max(10, Math.min(vw - 10, Math.round(tx)));
      const endY = Math.max(10, Math.min(vh - 10, Math.round(ty)));
      const startX = this.x;
      const startY = this.y;
      const dur = Math.max(80, Math.min(240, durationMs || 160));
      const t0 = performance.now();
      if (this.rafId) cancelAnimationFrame(this.rafId);
      const step = (now) => {
        const p = Math.min(1, (now - t0) / dur);
        const ease = 1 - Math.pow(1 - p, 3);
        this.x = Math.round(startX + (endX - startX) * ease);
        this.y = Math.round(startY + (endY - startY) * ease);
        if (this.pointerWrap) {
          this.pointerWrap.style.transform = 'translate3d(' + this.x + 'px,' + this.y + 'px,0)';
        }
        if (p < 1) this.rafId = requestAnimationFrame(step);
      };
      this.rafId = requestAnimationFrame(step);
    }

    ripple(x, y, color) {
      if (!this.ensureMounted() || !this.fxLayer) return;
      const c = color || '#38bdf8';
      const mk = (size, anim, dur) => {
        const el = document.createElement('div');
        el.style.cssText =
          'position:fixed;left:' + x + 'px;top:' + y + 'px;width:' + size + 'px;height:' + size + 'px;' +
          'border-radius:999px;border:2px solid ' + c + ';background:' + c + '22;' +
          'pointer-events:none;animation:' + anim + ' ' + dur + 'ms cubic-bezier(0.22,1,0.36,1) forwards;';
        this.fxLayer.appendChild(el);
        setTimeout(() => el.remove(), dur + 40);
      };
      mk(26, 'openbuaRippleOuter', 520);
      mk(16, 'openbuaRippleInner', 380);
    }

    clickAt(x, y, label) {
      this.moveTo(x, y, 140);
      this.showBadge(label ? 'Click ' + label : 'Click', '#38bdf8');
      if (this.cursorImg) {
        this.cursorImg.style.transform = 'scale(0.84) rotate(-8deg)';
        setTimeout(() => { if (this.cursorImg) this.cursorImg.style.transform = 'scale(1) rotate(0deg)'; }, 150);
      }
      this.ripple(Math.round(x), Math.round(y), '#38bdf8');
    }

    typeAt(x, y, label) {
      this.moveTo(x, y, 140);
      this.showBadge(label ? 'Type ' + label : 'Typing', '#34d399');
      this.ripple(Math.round(x), Math.round(y), '#34d399');
    }

    scroll(dir) {
      if (!this.ensureMounted()) return;
      const vw = window.innerWidth || 400;
      const vh = window.innerHeight || 700;
      this.moveTo(vw * 0.52, vh * 0.5, 120);
      this.showBadge('Scroll ' + (dir || 'down'), '#a78bfa');
      if (this.fxLayer) {
        const up = dir === 'up' || dir === 'top';
        const chev = document.createElement('div');
        chev.textContent = up ? '▲' : '▼';
        chev.style.cssText =
          'position:fixed;left:50%;top:50%;font-size:18px;font-weight:700;color:#a78bfa;' +
          'text-shadow:0 2px 10px rgba(167,139,250,0.6);pointer-events:none;' +
          'animation:' + (up ? 'openbuaScrollChevronUp' : 'openbuaScrollChevronDown') + ' 480ms ease forwards;';
        this.fxLayer.appendChild(chev);
        setTimeout(() => chev.remove(), 520);
      }
    }

    scan() {
      if (!this.ensureMounted() || !this.fxLayer) return;
      const beam = document.createElement('div');
      beam.style.cssText =
        'position:fixed;left:0;right:0;top:0;height:3px;' +
        'background:linear-gradient(90deg,transparent,#38bdf8,transparent);' +
        'box-shadow:0 0 14px #38bdf8;pointer-events:none;' +
        'animation:openbuaScanSweep 420ms ease-out forwards;';
      this.fxLayer.appendChild(beam);
      setTimeout(() => beam.remove(), 460);
    }
  }

  window.__openbuaCursor = new OpenBuaCursor();
})();
