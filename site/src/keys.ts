// Keyboard keys as games see them.
// sdl  = the SDL scancode the engine uses (and the name games write as :Q, :F5 ...)
// code = the browser's KeyboardEvent.code, used to press the key for the game
export type Key = { sdl: number; sym: string; code: string; label: string };

const KEYS: Key[] = [];
const add = (sdl: number, sym: string, code: string, label = sym) => KEYS.push({ sdl, sym, code, label });

for (let i = 0; i < 26; i++) {
  const L = String.fromCharCode(65 + i);
  add(4 + i, L, "Key" + L);
}
for (let i = 1; i <= 9; i++) add(29 + i, "NUMBER_" + i, "Digit" + i, String(i));
add(39, "NUMBER_0", "Digit0", "0");
add(40, "RETURN", "Enter", "Enter");
add(41, "ESCAPE", "Escape", "Esc");
add(42, "BACKSPACE", "Backspace", "Backspace");
add(43, "TAB", "Tab", "Tab");
add(44, "SPACE", "Space", "Space");
add(45, "MINUS", "Minus", "-");
add(46, "EQUALS", "Equal", "=");
add(47, "LEFTBRACKET", "BracketLeft", "[");
add(48, "RIGHTBRACKET", "BracketRight", "]");
add(49, "BACKSLASH", "Backslash", "\\");
add(51, "SEMICOLON", "Semicolon", ";");
add(52, "APOSTROPHE", "Quote", "'");
add(53, "GRAVE", "Backquote", "`");
add(54, "COMMA", "Comma", ",");
add(55, "PERIOD", "Period", ".");
add(56, "SLASH", "Slash", "/");
add(57, "CAPSLOCK", "CapsLock", "Caps Lock");
for (let i = 1; i <= 12; i++) add(57 + i, "F" + i, "F" + i);
add(73, "INSERT", "Insert", "Insert");
add(74, "HOME", "Home", "Home");
add(75, "PAGEUP", "PageUp", "Page Up");
add(76, "DELETE", "Delete", "Delete");
add(77, "END", "End", "End");
add(78, "PAGEDOWN", "PageDown", "Page Down");
add(79, "RIGHT", "ArrowRight", "→");
add(80, "LEFT", "ArrowLeft", "←");
add(81, "DOWN", "ArrowDown", "↓");
add(82, "UP", "ArrowUp", "↑");
add(84, "KP_DIVIDE", "NumpadDivide", "Num /");
add(85, "KP_MULTIPLY", "NumpadMultiply", "Num *");
add(86, "KP_MINUS", "NumpadSubtract", "Num -");
add(87, "KP_PLUS", "NumpadAdd", "Num +");
add(88, "KP_ENTER", "NumpadEnter", "Num Enter");
for (let i = 1; i <= 9; i++) add(88 + i, "KP_" + i, "Numpad" + i, "Num " + i);
add(98, "KP_0", "Numpad0", "Num 0");
add(99, "KP_PERIOD", "NumpadDecimal", "Num .");
add(224, "LCTRL", "ControlLeft", "Ctrl");
add(225, "LSHIFT", "ShiftLeft", "Shift");
add(226, "LALT", "AltLeft", "Alt");
add(228, "RCTRL", "ControlRight", "Right Ctrl");
add(229, "RSHIFT", "ShiftRight", "Right Shift");
add(230, "RALT", "AltRight", "Right Alt");

export const ALL_KEYS = KEYS;
export const keyBySdl = new Map(KEYS.map((k) => [k.sdl, k]));
export const keyBySym = new Map(KEYS.map((k) => [k.sym, k]));
export const keyByCode = new Map(KEYS.map((k) => [k.code, k]));

// Windows virtual-key code -> SDL scancode, copied from the engine (input-retro.cpp)
// so `GetAsyncKeyState.call(0x51)` and `Input.triggerex?(0x51)` are read the same way.
// prettier-ignore
const VK_TO_SDL = [0,0,0,155,0,0,0,0,42,43,0,0,156,40,0,0,0,0,0,72,57,0,0,0,0,0,0,41,0,0,0,0,44,75,78,77,74,80,82,79,81,119,0,116,70,73,76,117,39,30,31,32,33,34,35,36,37,38,0,0,0,0,0,0,0,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,227,231,101,0,282,98,89,90,91,92,93,94,95,96,97,85,87,40,86,220,84,58,59,60,61,62,63,64,65,66,67,68,69,104,105,106,107,108,109,110,111,112,113,114,115,0,0,0,0,0,0,0,0,83,71,0,0,0,0,0,0,0,0,0,0,0,0,0,0,225,229,224,228,226,230,270,271,273,272,268,0,269,262,129,128,258,259,260,261,265,263,0,0,0,0,51,46,54,45,55,56,53,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,47,49,48,52,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,163,164,0,261,0,0,0,156];
export const sdlFromVk = (vk: number) => VK_TO_SDL[vk] || 0;

// RGSS's own F5–F9 buttons (Input::F5 ...). The player wires each to the matching
// keyboard key, so treating them as keys keeps everything in one system.
export const RGSS_F: Record<string, number> = { F5: 62, F6: 63, F7: 64, F8: 65, F9: 66 };

// Controller buttons that can be given to a game key (standard Gamepad API numbering).
// `frees` is the RGSS button code whose usual job is switched off, so one press
// doesn't do two things.
export const PAD_BUTTONS: { index: number; label: string; frees: number | null }[] = [
  { index: 8, label: "Select / Back / View", frees: null },
  { index: 9, label: "Start / Menu", frees: 23 },
  { index: 6, label: "Left trigger (LT / L2)", frees: 22 },
  { index: 7, label: "Right trigger (RT / R2)", frees: 21 },
  { index: 10, label: "Left stick press (L3)", frees: 15 },
  { index: 11, label: "Right stick press (R3)", frees: 16 },
  { index: 4, label: "Left bumper (LB / L1)", frees: 17 },
  { index: 5, label: "Right bumper (RB / R1)", frees: 18 },
];
