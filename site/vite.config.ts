import { defineConfig } from "vite";

export default defineConfig({
  base: "",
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
