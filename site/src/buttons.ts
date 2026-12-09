// Custom buttons: lets a game's own extra keys (a quest log on Q, a registered item
// on F5, a run toggle on R ...) be pressed from a remapped keyboard key, a spare
// controller button or an on-screen button. Everything ends up as the game's own
// keyboard key, which the engine passes straight to the game's scripts.
import { ALL_KEYS, keyByCode, keyBySdl, PAD_BUTTONS } from "./keys";
import type { ScanResult } from "./scan";

export type Bind = {
  sdl: number; // the key the game reads
  name?: string; // what it does, e.g. "Quest log"
  kb?: string; // KeyboardEvent.code the player presses instead (unset = the same key)
  pad?: number; // standard Gamepad API button index
  touch: boolean; // show an on-screen button on phones and tablets
};

type GameLike = { title: string; binds?: Bind[]; scan?: ScanResult };

const esc = (s: string) => s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
const tidy = (w: string) => w.replace(/\.rb$/i, "").replace(/^\d+_/, "").replace(/_/g, " ");
const keyLabel = (sdl: number) => keyBySdl.get(sdl)?.label ?? "Key " + sdl;
export const bindLabel = (b: Bind) => b.name?.trim() || keyLabel(b.sdl);

// ---- The Buttons screen ---------------------------------------------------------
export const openButtons = async (g: GameLike, ensureScan: () => Promise<ScanResult | undefined>, onChange: () => void) => {
  const dlg = document.getElementById("keysDlg") as HTMLDialogElement;
  const body = dlg.querySelector<HTMLElement>(".kbody")!;
  dlg.querySelector("h2")!.textContent = "Buttons for " + g.title;
  body.innerHTML = `<p class="soft">Looking through the game's scripts…</p>`;
  if (!dlg.open) dlg.showModal();
  const scan = await ensureScan().catch(() => undefined);
  g.binds ??= [];
  let capturing: ((e: KeyboardEvent) => void) | null = null;
  const stopCapture = () => {
    if (capturing) window.removeEventListener("keydown", capturing, true);
    capturing = null;
  };
  dlg.onclose = stopCapture;

  const draw = () => {
    stopCapture();
    const binds = g.binds!;
    const have = new Set(binds.map((b) => b.sdl));
    const todo = (scan?.keys ?? []).filter((k) => !have.has(k.sdl));
    const usedPads = new Set(binds.map((b) => b.pad).filter((p) => p !== undefined));
    let h = "";
    h += `<p class="soft">On a keyboard, a game's own keys already work. Add them here to give them a different keyboard key, a controller button, or an on-screen button for phones.</p>`;
    if (scan?.controlsMenu)
      h += `<p class="tip">This game has its own controls screen, usually under Options. Keys you change there work here too. Add them below so controllers and phones can reach them.</p>`;
    h += `<h3>Keys this game uses</h3>`;
    if (!scan) h += `<p class="soft">The game's scripts couldn't be read, so add keys by hand below.</p>`;
    else if (!scan.keys.length) h += `<p class="soft">No extra keys found in its ${scan.scripts} scripts. The usual buttons cover it. You can still add a key below.</p>`;
    else if (!todo.length) h += `<p class="soft">All of them are set up below.</p>`;
    else {
      h += `<div class="chips">` + todo.map((k) => `<button class="chip" data-add="${k.sdl}"><b>${esc(keyLabel(k.sdl))}</b> <span>${esc(k.where.map(tidy).join(", "))}</span> +</button>`).join("") + `</div>`;
      if (todo.length > 1) h += `<button class="btn" data-addall>Add all ${todo.length}</button>`;
    }
    h += `<h3>Your buttons</h3>`;
    if (!binds.length) h += `<p class="soft">None yet.</p>`;
    for (const [i, b] of binds.entries()) {
      const k = keyLabel(b.sdl);
      h += `<div class="bind" data-i="${i}">
        <div class="brow"><span class="gk">${esc(k)}</span>
          <input class="bname" placeholder="What it does (optional)" value="${esc(b.name ?? "")}" maxlength="24">
          <button class="x" data-del title="Remove">✕</button></div>
        <div class="brow">
          <label>Keyboard <button class="btn kb">${b.kb && b.kb !== keyBySdl.get(b.sdl)?.code ? esc(keyByCode.get(b.kb)?.label ?? b.kb) : "Same key (" + esc(k) + ")"}</button></label>
          <label>Controller <select class="padsel"><option value="">None</option>${PAD_BUTTONS.map((p) => `<option value="${p.index}" ${b.pad === p.index ? "selected" : ""} ${usedPads.has(p.index) && b.pad !== p.index ? "disabled" : ""}>${esc(p.label)}</option>`).join("")}</select></label>
          <label class="ck"><input type="checkbox" class="touch" ${b.touch ? "checked" : ""}> On screen</label>
        </div></div>`;
    }
    h += `<div class="brow addrow"><select class="addkey"><option value="">Add another key…</option>${ALL_KEYS.filter((k) => !have.has(k.sdl)).map((k) => `<option value="${k.sdl}">${esc(k.label)}</option>`).join("")}</select></div>`;
    h += `<p class="soft small">A controller button you pick stops doing its usual job in this game, so one press doesn't do two things.</p>`;
    body.innerHTML = h;

    const nameFor = (sdl: number) => scan?.keys.find((k) => k.sdl === sdl)?.where[0] && tidy(scan!.keys.find((k) => k.sdl === sdl)!.where[0]).slice(0, 24);
    const addKey = (sdl: number) => binds.push({ sdl, name: nameFor(sdl), touch: true });
    for (const c of body.querySelectorAll<HTMLElement>("[data-add]")) c.onclick = () => { addKey(+c.dataset.add!); onChange(); draw(); };
    body.querySelector<HTMLElement>("[data-addall]")?.addEventListener("click", () => { todo.forEach((k) => addKey(k.sdl)); onChange(); draw(); });
    body.querySelector<HTMLSelectElement>(".addkey")!.onchange = (e) => {
      const v = (e.target as HTMLSelectElement).value;
      if (v) { binds.push({ sdl: +v, touch: true }); onChange(); draw(); }
    };
    for (const row of body.querySelectorAll<HTMLElement>(".bind")) {
      const b = binds[+row.dataset.i!];
      row.querySelector<HTMLInputElement>(".bname")!.oninput = (e) => { b.name = (e.target as HTMLInputElement).value; onChange(); };
      row.querySelector<HTMLElement>("[data-del]")!.onclick = () => { binds.splice(binds.indexOf(b), 1); onChange(); draw(); };
      row.querySelector<HTMLSelectElement>(".padsel")!.onchange = (e) => {
        const v = (e.target as HTMLSelectElement).value;
        b.pad = v === "" ? undefined : +v;
        onChange();
        draw();
      };
      row.querySelector<HTMLInputElement>(".touch")!.onchange = (e) => { b.touch = (e.target as HTMLInputElement).checked; onChange(); };
      const kbBtn = row.querySelector<HTMLButtonElement>(".kb")!;
      kbBtn.onclick = () => {
        stopCapture();
        kbBtn.textContent = "Press a key… (Esc: same key)";
        capturing = (e: KeyboardEvent) => {
          e.preventDefault();
          e.stopPropagation();
          b.kb = e.code === "Escape" ? undefined : e.code;
          onChange();
          draw();
        };
        window.addEventListener("keydown", capturing, true);
      };
    }
  };
  draw();
};

// ---- While playing ------------------------------------------------------------------
// `fire` presses or releases a key for the game by its KeyboardEvent.code.
export type Fire = (code: string, down: boolean) => void;

export const startBindings = (binds: Bind[], fire: () => Fire | null) => {
  const gameCode = (b: Bind) => keyBySdl.get(b.sdl)?.code;

  // Keyboard: a different key presses the game's key. Registered before the engine
  // starts, so this listener runs first and can stop the original key.
  const remap = new Map<string, string>();
  for (const b of binds) {
    const gc = gameCode(b);
    if (b.kb && gc && b.kb !== gc) remap.set(b.kb, gc);
  }
  const onKey = (e: KeyboardEvent) => {
    const to = remap.get(e.code);
    const f = fire();
    if (!to || !f) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    if (e.type === "keydown" && e.repeat) return;
    f(to, e.type === "keydown");
  };
  window.addEventListener("keydown", onKey, true);
  window.addEventListener("keyup", onKey, true);

  // Controller: watch the chosen buttons on every connected pad.
  const padBinds = binds.filter((b) => b.pad !== undefined && gameCode(b));
  const down = new Set<Bind>();
  const poll = () => {
    const f = fire();
    if (f && padBinds.length) {
      const pads = navigator.getGamepads?.() ?? [];
      for (const b of padBinds) {
        const on = pads.some((p) => p?.buttons[b.pad!]?.pressed);
        if (on !== down.has(b)) {
          f(gameCode(b)!, on);
          on ? down.add(b) : down.delete(b);
        }
      }
    }
    requestAnimationFrame(poll);
  };
  if (padBinds.length) requestAnimationFrame(poll);
};

// On-screen buttons for phones, placed above the A/B buttons.
export const touchButtons = (binds: Bind[], box: HTMLElement, fire: () => Fire | null) => {
  box.innerHTML = "";
  for (const b of binds.filter((x) => x.touch)) {
    const code = keyBySdl.get(b.sdl)?.code;
    if (!code) continue;
    const el = document.createElement("button");
    el.className = "xb";
    el.textContent = bindLabel(b);
    el.addEventListener("pointerdown", (e) => {
      e.preventDefault();
      el.setPointerCapture(e.pointerId);
      el.classList.add("on");
      fire()?.(code, true);
      navigator.vibrate?.(8);
    });
    for (const ev of ["pointerup", "pointercancel"])
      el.addEventListener(ev, () => {
        el.classList.remove("on");
        fire()?.(code, false);
      });
    box.append(el);
  }
  box.hidden = !box.childElementCount;
};

// Core and RetroArch settings the bindings need.
export const bindingConfig = (binds: Bind[]) => {
  const core: Record<string, string> = {};
  for (const b of binds) {
    const p = PAD_BUTTONS.find((x) => x.index === b.pad);
    if (p?.frees != null) core[`mkxp-z_button-${p.frees}`] = "none";
  }
  return core;
};
