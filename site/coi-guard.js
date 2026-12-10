/* FanDex: only the player page needs cross-origin isolation. Leave every other page,
   and cross-origin images (game art on the catalog), to the browser as normal. */
if (typeof window === "undefined") {
  self.addEventListener("fetch", (e) => {
    const r = e.request, u = new URL(r.url);
    if ((r.mode === "navigate" && !/\/play\.html$/.test(u.pathname)) ||
        (u.origin !== self.location.origin && r.destination === "image")) {
      e.stopImmediatePropagation();
    }
  });
}
