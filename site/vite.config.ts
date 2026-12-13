import { defineConfig, type Plugin } from "vite";

// Every build gets an id. Pages check version.json on load and switch to the
// new build if the browser kept an old copy (GitHub Pages lets browsers keep
// pages for 10 minutes, and the isolation helper reloads from that copy).
declare const process: { env: Record<string, string | undefined> };
const BUILD = process.env.GITHUB_SHA?.slice(0, 12) || String(Date.now());
// Version shown to people: 0.1.<build number> (like the app's 0.1.<number>).
const VERSION = `0.1.${process.env.GITHUB_RUN_NUMBER || "dev"}`;
const freshness = (): Plugin => ({
  name: "fandex-freshness",
  transformIndexHtml: (html) => html.replaceAll("%FANDEX_BUILD%", BUILD).replaceAll("%FANDEX_VERSION%", VERSION),
  generateBundle() {
    this.emitFile({ type: "asset", fileName: "version.json", source: JSON.stringify({ build: BUILD }) });
  },
});

export default defineConfig({
  base: "",
  plugins: [freshness()],
  build: {
    target: "es2022",
    rollupOptions: {
      input: { main: "index.html", play: "play.html" },
    },
  },
  server: {
    headers: {
      "Cross-Origin-Opener-Policy": "same-origin",
      "Cross-Origin-Embedder-Policy": "require-corp",
    },
  },
});
