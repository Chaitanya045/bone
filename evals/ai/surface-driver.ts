// Modular SurfaceDriver contract — decoupled from Chromium so the same agent core,
// just-bash sandbox, and memory layer can later drive Android OS (AccessibilityService)
// or any other visual surface.

export interface SurfaceElement {
  ref: string; // e.g. "@e1"
  role: string;
  text: string;
  value?: string;
  checked?: boolean;
  disabled?: boolean;
  rect: { x: number; y: number; w: number; h: number };
}

export interface SurfaceSnapshot {
  url: string;
  title: string;
  viewport: { width: number; height: number; scrollY: number; scrollHeight: number };
  elements: SurfaceElement[];
  textSummary: string;
}

export interface SurfaceModal {
  kind: "ask" | "done";
  title: string;
  body: string;
  choices?: string[];
}

export interface ScreenshotResult {
  mimeType: "image/jpeg" | "image/png";
  base64: string;
  width: number;
  height: number;
}

export interface TabInfo {
  id: number;
  active: boolean;
  title: string;
  url: string;
}

export interface SurfaceDriver {
  readonly kind: "browser" | "android-os";

  getState(): Promise<{ url: string; title: string; tabCount: number; viewport: { w: number; h: number } }>;
  snapshot(opts?: { all?: boolean }): Promise<SurfaceSnapshot>;
  screenshot(): Promise<ScreenshotResult>;

  tapRef(ref: string): Promise<string>;
  tapPoint(x: number, y: number): Promise<string>;
  typeInto(ref: string, text: string, opts?: { clear?: boolean; submit?: boolean }): Promise<string>;
  pressKey(key: string): Promise<string>;
  scroll(direction: "up" | "down" | "left" | "right", amountPx?: number): Promise<string>;
  wait(opts: { ms?: number; text?: string; selector?: string }): Promise<string>;

  // Browser-specific extensions (optional for non-browser drivers)
  openUrl?(url: string): Promise<string>;
  newTab?(url?: string): Promise<string>;
  listTabs?(): Promise<TabInfo[]>;
  switchTab?(id: number): Promise<string>;
  back?(): Promise<string>;
  forward?(): Promise<string>;
  reload?(): Promise<string>;
  evalJs?(expression: string): Promise<string>;
}
