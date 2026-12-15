// ChromiumSurfaceDriver: implements SurfaceDriver on real Chromium (mobile 390x844)
// with visual tap ripples, input highlight, compact interactive DOM snapshots (@e1..@eN),
// JPEG screenshots, and multi-tab management.

import type { BrowserContext, Page } from "playwright-core";
import type { ScreenshotResult, SurfaceDriver, SurfaceElement, SurfaceSnapshot, TabInfo } from "./surface-driver";

export class ChromiumSurfaceDriver implements SurfaceDriver {
  readonly kind = "browser" as const;
  private pages: Page[] = [];
  private activeIdx = 0;
  private lastRefs = new Map<string, SurfaceElement>();

  constructor(private readonly context: BrowserContext, initialPage: Page) {
    this.pages.push(initialPage);
    context.on("page", (p) => {
      if (!this.pages.includes(p)) {
        this.pages.push(p);
        this.activeIdx = this.pages.length - 1;
      }
    });
  }

  get activePage(): Page {
    this.pages = this.pages.filter((p) => !p.isClosed());
    if (this.activeIdx >= this.pages.length) this.activeIdx = Math.max(0, this.pages.length - 1);
    return this.pages[this.activeIdx];
  }

  private async showVisualTap(page: Page, x: number, y: number) {
    await page
      .evaluate(
        ([px, py]) => {
          const el = document.createElement("div");
          el.style.cssText = `
            position:fixed;left:${px}px;top:${py}px;width:36px;height:36px;
            margin:-18px 0 0 -18px;border-radius:50%;pointer-events:none;z-index:2147483647;
            border:2px solid #18181b;background:rgba(255,255,255,0.55);
            box-shadow:0 0 0 2px rgba(255,255,255,0.85);
            transition:transform 0.25s ease-out, opacity 0.25s ease-out;
          `;
          document.documentElement.appendChild(el);
          requestAnimationFrame(() => {
            el.style.transform = "scale(1.6)";
            el.style.opacity = "0";
          });
          setTimeout(() => el.remove(), 300);
        },
        [x, y],
      )
      .catch(() => {});
  }

  async getState() {
    const p = this.activePage;
    const vp = p.viewportSize() ?? { width: 390, height: 844 };
    return {
      url: p.url(),
      title: await p.title().catch(() => ""),
      tabCount: this.pages.filter((x) => !x.isClosed()).length,
      viewport: { w: vp.width, h: vp.height },
    };
  }

  async snapshot(opts?: { all?: boolean }): Promise<SurfaceSnapshot> {
    const p = this.activePage;
    const includeAll = Boolean(opts?.all);
    const data = await p.evaluate((all) => {
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      const interactiveSel = [
        "a[href]",
        "button",
        "input",
        "select",
        "textarea",
        "[role=button]",
        "[role=link]",
        "[role=tab]",
        "[role=checkbox]",
        "[role=radio]",
        "[role=switch]",
        "[role=option]",
        "[onclick]",
        "[data-ref-clickable]",
        "canvas",
      ].join(",");

      const nodes = Array.from(document.querySelectorAll(interactiveSel));
      const elements: Array<{
        ref: string;
        role: string;
        text: string;
        value?: string;
        checked?: boolean;
        disabled?: boolean;
        rect: { x: number; y: number; w: number; h: number };
      }> = [];

      let idx = 1;
      for (const el of nodes) {
        const htmlEl = el as HTMLElement;
        const style = window.getComputedStyle(htmlEl);
        if (style.display === "none" || style.visibility === "hidden" || parseFloat(style.opacity) === 0) {
          continue;
        }
        const r = htmlEl.getBoundingClientRect();
        if (r.width < 4 || r.height < 4) continue;
        const inViewport = r.bottom >= -40 && r.top <= vh + 40 && r.right >= 0 && r.left <= vw;
        if (!all && !inViewport) continue;

        const tag = htmlEl.tagName.toLowerCase();
        const role =
          htmlEl.getAttribute("role") ||
          (tag === "a"
            ? "link"
            : tag === "input"
              ? `input[${(htmlEl as HTMLInputElement).type || "text"}]`
              : tag);
        const label = (
          htmlEl.getAttribute("aria-label") ||
          (htmlEl as HTMLInputElement).placeholder ||
          htmlEl.innerText ||
          htmlEl.textContent ||
          htmlEl.getAttribute("name") ||
          htmlEl.id ||
          ""
        )
          .replace(/\s+/g, " ")
          .trim()
          .slice(0, 80);

        const ref = `@e${idx++}`;
        htmlEl.setAttribute("data-bone-ref", ref);
        const entry: (typeof elements)[number] = {
          ref,
          role,
          text: label,
          rect: {
            x: Math.round(r.left),
            y: Math.round(r.top),
            w: Math.round(r.width),
            h: Math.round(r.height),
          },
        };
        if (tag === "input" || tag === "textarea" || tag === "select") {
          const inp = htmlEl as HTMLInputElement;
          if (inp.type === "checkbox" || inp.type === "radio") {
            entry.checked = inp.checked;
          } else if (inp.value) {
            entry.value = inp.type === "password" ? "***" : inp.value.slice(0, 60);
          }
        }
        if ((htmlEl as HTMLButtonElement).disabled) entry.disabled = true;
        elements.push(entry);
        if (elements.length >= 80) break;
      }

      const rawText = (document.body?.innerText || "")
        .replace(/[ \t]+/g, " ")
        .replace(/\n{3,}/g, "\n\n")
        .trim()
        .slice(0, 2200);

      return {
        url: location.href,
        title: document.title,
        viewport: {
          width: vw,
          height: vh,
          scrollY: Math.round(window.scrollY),
          scrollHeight: Math.round(document.documentElement.scrollHeight),
        },
        elements,
        textSummary: rawText,
      };
    }, includeAll);

    this.lastRefs.clear();
    for (const el of data.elements) this.lastRefs.set(el.ref, el);
    return data;
  }

  async screenshot(): Promise<ScreenshotResult> {
    const p = this.activePage;
    const vp = p.viewportSize() ?? { width: 390, height: 844 };
    const buf = await p.screenshot({ type: "jpeg", quality: 72 });
    return {
      mimeType: "image/jpeg",
      base64: buf.toString("base64"),
      width: vp.width,
      height: vp.height,
    };
  }

  async tapRef(ref: string): Promise<string> {
    const p = this.activePage;
    const loc = p.locator(`[data-bone-ref="${ref}"]`).first();
    const count = await loc.count();
    if (count === 0) {
      const cached = this.lastRefs.get(ref);
      if (!cached) throw new Error(`Element ${ref} not found. Run 'browser snap' first.`);
      return this.tapPoint(cached.rect.x + cached.rect.w / 2, cached.rect.y + cached.rect.h / 2);
    }
    await loc.scrollIntoViewIfNeeded().catch(() => {});
    const box = await loc.boundingBox();
    if (!box) throw new Error(`Element ${ref} has no visible bounding box.`);
    const cx = Math.round(box.x + box.width / 2);
    const cy = Math.round(box.y + box.height / 2);
    await this.showVisualTap(p, cx, cy);
    await p.mouse.click(cx, cy);
    await p.waitForTimeout(180);
    return `Tapped ${ref} at (${cx}, ${cy}) -> ${p.url()}`;
  }

  async tapPoint(x: number, y: number): Promise<string> {
    const p = this.activePage;
    await this.showVisualTap(p, x, y);
    await p.mouse.click(x, y);
    await p.waitForTimeout(180);
    return `Tapped (${x}, ${y}) -> ${p.url()}`;
  }

  async typeInto(ref: string, text: string, opts?: { clear?: boolean; submit?: boolean }): Promise<string> {
    const p = this.activePage;
    const loc = p.locator(`[data-bone-ref="${ref}"]`).first();
    if ((await loc.count()) === 0) {
      throw new Error(`Element ${ref} not found. Run 'browser snap' first.`);
    }
    await loc.scrollIntoViewIfNeeded().catch(() => {});
    const box = await loc.boundingBox();
    if (box) await this.showVisualTap(p, Math.round(box.x + box.width / 2), Math.round(box.y + box.height / 2));
    await loc.click();
    if (opts?.clear !== false) {
      await loc.fill(text);
    } else {
      await loc.pressSequentially(text, { delay: 15 });
    }
    if (opts?.submit) {
      await p.keyboard.press("Enter");
      await p.waitForTimeout(220);
    }
    return `Typed "${text}" into ${ref}${opts?.submit ? " and submitted" : ""}`;
  }

  async pressKey(key: string): Promise<string> {
    const p = this.activePage;
    await p.keyboard.press(key);
    await p.waitForTimeout(150);
    return `Pressed ${key}`;
  }

  async scroll(direction: "up" | "down" | "left" | "right", amountPx = 450): Promise<string> {
    const p = this.activePage;
    const dx = direction === "right" ? amountPx : direction === "left" ? -amountPx : 0;
    const dy = direction === "down" ? amountPx : direction === "up" ? -amountPx : 0;
    const pos = await p.evaluate(
      ([x, y]) => {
        window.scrollBy({ left: x, top: y, behavior: "instant" });
        return { scrollY: Math.round(window.scrollY), scrollHeight: Math.round(document.documentElement.scrollHeight) };
      },
      [dx, dy],
    );
    return `Scrolled ${direction} ${amountPx}px (scrollY=${pos.scrollY}/${pos.scrollHeight})`;
  }

  async wait(opts: { ms?: number; text?: string; selector?: string }): Promise<string> {
    const p = this.activePage;
    if (opts.selector) {
      await p.waitForSelector(opts.selector, { timeout: 5000 });
      return `Selector ${opts.selector} appeared`;
    }
    if (opts.text) {
      await p.getByText(opts.text).first().waitFor({ timeout: 5000 });
      return `Text "${opts.text}" appeared`;
    }
    const ms = Math.min(5000, Math.max(50, opts.ms ?? 500));
    await p.waitForTimeout(ms);
    return `Waited ${ms}ms`;
  }

  async openUrl(url: string): Promise<string> {
    const p = this.activePage;
    await p.goto(url, { waitUntil: "domcontentloaded", timeout: 10000 });
    await p.waitForTimeout(150);
    return `Opened ${p.url()} — "${await p.title()}"`;
  }

  async newTab(url?: string): Promise<string> {
    const p = await this.context.newPage();
    if (!this.pages.includes(p)) this.pages.push(p);
    this.activeIdx = this.pages.indexOf(p);
    if (url) {
      await p.goto(url, { waitUntil: "domcontentloaded", timeout: 10000 });
      await p.waitForTimeout(150);
    }
    return `Opened tab #${this.activeIdx + 1}: ${p.url()} — "${await p.title()}"`;
  }

  async listTabs(): Promise<TabInfo[]> {
    this.pages = this.pages.filter((p) => !p.isClosed());
    const out: TabInfo[] = [];
    for (let i = 0; i < this.pages.length; i++) {
      out.push({
        id: i + 1,
        active: i === this.activeIdx,
        title: await this.pages[i].title().catch(() => ""),
        url: this.pages[i].url(),
      });
    }
    return out;
  }

  async switchTab(id: number): Promise<string> {
    this.pages = this.pages.filter((p) => !p.isClosed());
    const idx = id - 1;
    if (idx < 0 || idx >= this.pages.length) {
      throw new Error(`Invalid tab id ${id} (open tabs: 1..${this.pages.length})`);
    }
    this.activeIdx = idx;
    const p = this.pages[idx];
    await p.bringToFront();
    return `Switched to tab #${id}: ${p.url()} — "${await p.title()}"`;
  }

  async back(): Promise<string> {
    const p = this.activePage;
    await p.goBack({ waitUntil: "domcontentloaded", timeout: 8000 }).catch(() => {});
    return `Back -> ${p.url()}`;
  }

  async forward(): Promise<string> {
    const p = this.activePage;
    await p.goForward({ waitUntil: "domcontentloaded", timeout: 8000 }).catch(() => {});
    return `Forward -> ${p.url()}`;
  }

  async reload(): Promise<string> {
    const p = this.activePage;
    await p.reload({ waitUntil: "domcontentloaded", timeout: 8000 });
    return `Reloaded ${p.url()}`;
  }

  async evalJs(expression: string): Promise<string> {
    const p = this.activePage;
    const val = await p.evaluate((code) => {
      // eslint-disable-next-line no-eval
      const res = (0, eval)(code);
      return res === undefined ? null : res;
    }, expression);
    return JSON.stringify(val, null, 2)?.slice(0, 4000) ?? "null";
  }
}
