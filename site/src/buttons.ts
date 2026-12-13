// Custom buttons: lets a game's own extra keys (a quest log on Q, a registered item
// on F5, a run toggle on R ...) be pressed from a remapped keyboard key, a spare
// controller button or an on-screen button. Everything ends up as the game's own
// keyboard key, which the engine passes straight to the game's scripts.
import { ALL_KEYS, keyBySdl, PAD_BUTTONS } from "./keys";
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
const keyLabel = (sdl: number) => keyBySdl.get(sdl)?.label ?? "Key " + sdl;
export const bindLabel = (b: Bind) => b.name?.trim() || keyLabel(b.sdl);

// ---- The Buttons screen ---------------------------------------------------------
// One row per extra key: pick a controller button and/or show it on screen.
const tidy = (w: string) =>
  w.replace(/\.rb$/i, "").replace(/^\d+_/, "").replace(/[_\[\]]+/g, " ").replace(/\s+/g, " ").trim();
// Script names come from the game's developer, often in Spanish, Portuguese,
// French, German or Italian. Translate the common words so the list reads in English.
const WORDS: Record<string, string> = {
  atajos: "shortcuts", atajo: "shortcut", teclado: "keyboard", teclas: "keys", tecla: "key",
  menu: "menu", "menú": "menu", mochila: "bag", bolsa: "bag", guardar: "save", guardado: "save", cargar: "load",
  correr: "run", bici: "bike", bicicleta: "bike", mapa: "map", pantalla: "screen", completa: "full", sistema: "system",
  juego: "game", jogo: "game", objetos: "items", objeto: "item", registrados: "registered", rapido: "quick", "rápido": "quick",
  velocidad: "speed", "misión": "quest", misiones: "quests", mision: "quest", diario: "journal", opciones: "options",
  controles: "controls", control: "controls", seguir: "follow", seguidor: "follower", acompañante: "follower",
  atalhos: "shortcuts", mochilla: "bag", salvar: "save", velocidade: "speed", "missões": "quests",
  raccourcis: "shortcuts", clavier: "keyboard", sac: "bag", sauvegarde: "save", vitesse: "speed", carte: "map",
  tastatur: "keyboard", tasten: "keys", schnell: "quick", karte: "map", tastiera: "keyboard", scorciatoie: "shortcuts", zaino: "bag",
};
const english = (w: string) =>
  w.split(" ").map((x) => { const t = WORDS[x.toLowerCase()]; return t ? (x[0] === x[0].toUpperCase() ? t[0].toUpperCase() + t.slice(1) : t) : x; }).join(" ");
const PAD_SHORT: Record<number, string> = { 8: "Select", 9: "Start", 6: "LT / L2", 7: "RT / R2", 10: "L3 (stick)", 11: "R3 (stick)", 4: "LB / L1", 5: "RB / R1" };

export const openButtons = async (g: GameLike, ensureScan: () => Promise<ScanResult | undefined>, onChange: () => void) => {
  const dlg = document.getElementById("keysDlg") as HTMLDialogElement;
  const body = dlg.querySelector<HTMLElement>(".kbody")!;
  dlg.querySelector("h2")!.textContent = "Extra buttons";
  body.innerHTML = `<p class="soft">Looking through the game…</p>`;
  if (!dlg.open) dlg.showModal();
  const scan = await ensureScan().catch(() => undefined);
  g.binds ??= [];
  const binds = g.binds;

  const draw = () => {
    // Rows: every key the game uses, plus any key added by hand.
    const rows = new Map<number, string>();
    for (const k of scan?.keys ?? []) rows.set(k.sdl, english(tidy(k.where[0] ?? "")));
    for (const b of binds) if (!rows.has(b.sdl)) rows.set(b.sdl, b.name ?? "");
    const usedPads = new Set(binds.map((b) => b.pad).filter((p) => p !== undefined));
    let h = `<p class="soft">These are the extra keys this game uses. On a keyboard they already work, so you only need this with a controller or on a phone: pick a controller button, or tick <b>On screen</b> for a touch button.</p>`;
    if (scan?.controlsMenu) h += `<p class="tip">This game also has its own controls screen in its Options menu.</p>`;
    if (!rows.size) h += `<p class="empty">No extra keys needed. The normal buttons cover everything in this game.</p>`;
    else {
      h += `<div class="krows">`;
      for (const [sdl, what] of rows) {
        const b = binds.find((x) => x.sdl === sdl);
        h += `<div class="krow" data-sdl="${sdl}">
          <span class="gk">${esc(keyLabel(sdl))}</span>
          <span class="what">${what ? `<small>Used by</small>${esc(what)}` : "Extra key"}</span>
          <select class="padsel" aria-label="Controller button for ${esc(keyLabel(sdl))}"><option value="">No controller button</option>${PAD_BUTTONS.map((p) => `<option value="${p.index}" ${b?.pad === p.index ? "selected" : ""} ${usedPads.has(p.index) && b?.pad !== p.index ? "disabled" : ""}>${esc(PAD_SHORT[p.index] ?? p.label)}</option>`).join("")}</select>
          <label class="ck"><input type="checkbox" class="touch" ${b?.touch ? "checked" : ""}> On screen</label>
        </div>`;
      }
      h += `</div>`;
    }
    h += `<details class="more"><summary>Add a key that's missing</summary>
      <select class="addkey"><option value="">Choose a key…</option>${ALL_KEYS.filter((k) => !rows.has(k.sdl)).map((k) => `<option value="${k.sdl}">${esc(k.label)}</option>`).join("")}</select></details>`;
    body.innerHTML = h;

    const update = (sdl: number, change: Partial<Bind>) => {
      let b = binds.find((x) => x.sdl === sdl);
      if (!b) {
        b = { sdl, name: rows.get(sdl) || undefined, touch: false };
        binds.push(b);
      }
      Object.assign(b, change);
      // A key with nothing set is simply not listed as a button.
      if (b.pad === undefined && !b.touch && !b.kb) binds.splice(binds.indexOf(b), 1);
      onChange();
      draw();
    };
    for (const row of body.querySelectorAll<HTMLElement>(".krow")) {
      const sdl = +row.dataset.sdl!;
      row.querySelector<HTMLSelectElement>(".padsel")!.onchange = (e) => {
        const v = (e.target as HTMLSelectElement).value;
        update(sdl, { pad: v === "" ? undefined : +v });
      };
      row.querySelector<HTMLInputElement>(".touch")!.onchange = (e) => update(sdl, { touch: (e.target as HTMLInputElement).checked });
    }
    body.querySelector<HTMLSelectElement>(".addkey")!.onchange = (e) => {
      const v = (e.target as HTMLSelectElement).value;
      if (v) update(+v, { touch: true });
    };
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
