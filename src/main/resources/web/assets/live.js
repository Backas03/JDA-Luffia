import { LyricScreen, PlayClock, clockText, element } from "./screen.js";
import { DemoBot } from "./demo.js";
import { RemoteBot } from "./remote.js";

const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 2];
const REPEATS = ["NO_REPEAT", "REPEAT_ALL", "REPEAT_CURRENT"];
const REPEAT_NAMES = { NO_REPEAT: "반복 안 함", REPEAT_ALL: "전체 반복", REPEAT_CURRENT: "한 곡 반복" };
const SVG = "http://www.w3.org/2000/svg";
const NOTICE_MS = 3200;
const SURE_MS = 4000;
const VOLUME_EVERY_MS = 150;
const SETTLE_MS = 900;
const EXPIRED = {
  heading: "이 링크는 끝났어요",
  detail: "봇이 통화방을 나가면 링크도 같이 끝나요. 디스코드 곡 카드에서 조작을 누르고 웹 조작판을 다시 열어 주세요.",
};
const MESSAGES = {
  IDLE: { heading: "지금 나오는 노래가 없어요", detail: "곡을 추가하면 바로 틀어요." },
  WAITING: { heading: "가사를 찾고 있어요", detail: "" },
  NONE: { heading: "이 곡은 가사가 없어요", detail: "노래는 계속 조작할 수 있어요." },
};
const TROUBLE = { heading: "지금은 연결할 수 없어요", detail: "보는 사람이 많거나 봇이 잠시 쉬고 있어요. 연결되면 바로 이어서 보여 드릴게요." };

const body = document.body;
const all = (selector) => [...document.querySelectorAll(selector)];
const find = (name) => document.querySelector(`[data-${name}]`);
const page = {
  art: find("art"), title: find("title"), author: find("author"), credit: find("credit"), queue: find("queue"), queued: find("queued"), queueNote: find("queue-note"),
  openSearch: find("open-search"), search: document.getElementById("search"), found: find("found"), place: find("place"), fullscreen: find("fullscreen"),
  leave: find("leave"), heading: find("heading"), detail: find("detail"), notice: find("notice"), whole: find("whole"), speeds: find("speeds"),
  equalizer: find("equalizer"), karaoke: find("karaoke"), offset: find("offset"), autoplay: find("autoplay"), repeat: find("repeat"),
  position: find("position"), length: find("length"), seek: find("seek"), volume: find("volume"), volumeValue: find("volume-value"),
  play: document.querySelector('[data-act="toggle"]'), interlude: document.querySelector('[data-act="interlude"]'), aiShuffle: document.querySelector('[data-act="ai-shuffle"]'),
  previous: document.querySelector('[data-act="previous"]'),
};
const bot = location.pathname === "/live/demo" ? new DemoBot() : new RemoteBot(location.pathname);
const clock = new PlayClock();

let song = null;
let panel = null;
let whole = false;
let connected = true;
let seeking = false;
let seeksSent = 0;
let searches = 0;
let shownOptions = "";
let volumeTouchedAt = -Infinity;
let noticeTimer = 0;
let sureTimer = 0;
let wakeLock = null;

function put(node, text) {
  if (node.textContent !== text) node.textContent = text;
}

function icon(name) {
  const svg = document.createElementNS(SVG, "svg");
  svg.classList.add("icon");
  const use = document.createElementNS(SVG, "use");
  use.setAttribute("href", `#${name}`);
  svg.append(use);
  return svg;
}

function notify(text) {
  clearTimeout(noticeTimer);
  page.notice.classList.remove("gone");
  put(page.notice, text);
  noticeTimer = setTimeout(() => page.notice.classList.add("gone"), NOTICE_MS);
}

async function act(action, command) {
  const reply = await bot.act(action, command);
  if (reply.notice) notify(reply.notice);
  return reply;
}

function has(status) {
  return song?.status === status;
}

function arrange() {
  if (!song) return;
  const plain = has("PLAIN");
  const lyrics = has("LYRICS") || plain;
  body.dataset.view = !lyrics ? "message" : whole || plain ? "whole" : "lyrics";
  body.classList.toggle("untimed", plain);
  screen.showWhole(whole || plain);
  page.whole.setAttribute("aria-pressed", String(whole));
  put(page.whole, whole ? "큰 가사" : "전체 가사");
  if (!lyrics) {
    put(page.heading, MESSAGES[song.status].heading);
    put(page.detail, song.note ?? MESSAGES[song.status].detail);
  }
}

function describe() {
  if (!panel) return;
  const where = panel.channel ? `${panel.channel}에서 ` : "";
  put(page.place, !connected ? "다시 연결하는 중"
    : !panel.allowed ? "보기 전용 · 봇과 같은 통화방에 들어오면 조작할 수 있어요"
      : has("IDLE") ? `${where}기다리는 중`
        : `${where}${clock.paused ? "일시정지" : "재생 중"}`);
}

function permit() {
  const allowed = connected && Boolean(panel?.allowed);
  const playing = Boolean(song) && !has("IDLE");
  const timed = has("LYRICS");
  const seekable = playing && Boolean(panel?.seekable);
  const rules = {
    "previous-line": timed && seekable, "next-line": timed && seekable, interlude: timed && seekable, "lyrics-later": timed, "lyrics-earlier": timed,
    back: seekable, forward: seekable, previous: Boolean(panel?.previous), next: playing, toggle: playing, autoplay: true,
  };
  for (const button of all("[data-act]")) button.disabled = !allowed || !(rules[button.dataset.act] ?? playing) || button.ariaBusy === "true";
  for (const control of [page.equalizer, page.volume, ...all("[data-speeds] button, [data-karaoke] button")]) control.disabled = !allowed || !playing;
  for (const control of [page.repeat, page.openSearch, page.leave, ...all(".drop, .pick-track, #search *")]) control.disabled = !allowed || control.ariaBusy === "true";
  page.seek.disabled = !allowed || !seekable || !(song?.lengthMs > 0);
  screen.allowPicking(allowed && seekable);
}

function applySong(next) {
  const sameSong = song?.title === next.title && song?.author === next.author && song?.lengthMs === next.lengthMs;
  if (!sameSong) seeking = false;
  song = next;
  if (next.clock) clock.set(next.clock);
  const idle = has("IDLE");
  put(page.title, idle ? "" : next.title);
  put(page.author, idle ? "" : next.author ?? "");
  put(page.credit, next.aiGenerated ? "AI가 받아 적은 가사예요" : "");
  document.title = idle ? "Luffia 웹 조작판" : `${next.title} · Luffia`;
  if (next.color) {
    document.documentElement.style.setProperty("--album", next.color);
  }
  if (page.art.getAttribute("src") !== (next.artwork ?? null)) {
    page.art.hidden = true;
    if (next.artwork) page.art.src = next.artwork;
    else page.art.removeAttribute("src");
  }
  put(page.length, next.lengthMs > 0 ? clockText(next.lengthMs) : "");
  page.seek.max = Math.max(1, next.lengthMs);
  screen.setLines(next.lines ?? [], !has("PLAIN"), sameSong);
  arrange();
  applyClock();
}

function applyClock() {
  const paused = clock.paused;
  page.play.setAttribute("aria-label", paused ? "재생" : "일시정지");
  page.play.querySelector("use").setAttribute("href", paused ? "#play" : "#pause");
  for (const button of page.speeds.children) button.setAttribute("aria-pressed", String(Number(button.value) === clock.speed));
  describe();
  permit();
}

function trackRow(track, end) {
  const cover = track.artwork ? element("img", "cover") : element("span", "cover");
  if (track.artwork) {
    cover.alt = "";
    cover.loading = "lazy";
    cover.src = track.artwork;
  }
  const names = element("div", "", element("b", "", track.title), element("small", "", track.auto ? `${track.author ?? ""} · 비슷한 곡` : track.author ?? ""));
  return [cover, names, end];
}

function lengthOf(track) {
  return element("time", "", track.lengthMs > 0 ? clockText(track.lengthMs) : "라이브");
}

function queueRow(track) {
  const drop = element("button", "drop", icon("close"));
  drop.type = "button";
  drop.setAttribute("aria-label", `${track.title} 빼기`);
  drop.addEventListener("click", () => act("remove", { text: track.id }));
  const row = element("li", "", ...trackRow(track, element("div", "end", drop, lengthOf(track))));
  row.shows = JSON.stringify(track);
  return row;
}

function showQueue(tracks) {
  const list = page.queue;
  const focusedAt = [...list.children].findIndex((row) => row.contains(document.activeElement));
  const old = new Map([...list.children].map((row) => [row.shows, row]));
  const rows = tracks.map((track) => {
    const key = JSON.stringify(track);
    const row = old.get(key) ?? queueRow(track);
    old.delete(key);
    return row;
  });
  for (const row of old.values()) row.remove();
  rows.forEach((row, i) => {
    if (list.children[i] !== row) list.insertBefore(row, list.children[i] ?? null);
  });
  while (list.children.length > rows.length) list.lastElementChild.remove();
  if (focusedAt >= 0 && !list.contains(document.activeElement)) {
    (rows[Math.min(focusedAt, rows.length - 1)]?.querySelector(".drop") ?? page.openSearch).focus({ preventScroll: true });
  }
}

function applyPanel(next) {
  if (panel && next.news && next.news !== panel.news) notify(next.news);
  panel = next;
  showQueue(next.queue);
  put(page.queued, next.queued > 0 ? String(next.queued) : "");
  const hidden = next.queued - next.queue.length;
  put(page.queueNote, next.queued === 0 ? "대기열이 비어 있어요." : hidden > 0 ? `${hidden}곡이 더 있어요.` : "");
  put(page.offset, signedSeconds(next.offsetMs));
  page.equalizer.value = next.equalizer;
  for (const button of page.karaoke.children) button.setAttribute("aria-pressed", String(button.value === next.karaoke));
  page.autoplay.setAttribute("aria-checked", String(next.autoplay));
  put(page.repeat.querySelector("span"), REPEAT_NAMES[next.repeat]);
  page.repeat.classList.toggle("on", next.repeat !== "NO_REPEAT");
  if (performance.now() - volumeTouchedAt > SETTLE_MS) showVolume(next.volume, true);
  describe();
  permit();
}

function signedSeconds(ms) {
  if (ms === 0) return "0초";
  return `${ms > 0 ? "+" : "−"}${(Math.abs(ms) / 1000).toFixed(1)}초`;
}

function showVolume(volume, move) {
  if (move) page.volume.value = volume;
  page.volume.style.setProperty("--fill", `${(volume / Number(page.volume.max)) * 100}%`);
  put(page.volumeValue, String(volume));
}

function applyOptions(options) {
  const key = JSON.stringify(options);
  if (key === shownOptions) return;
  shownOptions = key;
  page.volume.max = options.maxVolume;
  page.equalizer.replaceChildren(...options.equalizers.map(({ id, name }) => new Option(name, id)));
  page.karaoke.replaceChildren(...options.karaokeModes.map(({ id, name }) => choice(id, name, () => act("karaoke", { text: id }))));
}

function choice(value, name, onClick) {
  const button = element("button", "", name);
  button.type = "button";
  button.value = value;
  button.setAttribute("aria-pressed", "false");
  button.addEventListener("click", onClick);
  return button;
}

function showPosition(position) {
  put(page.position, clockText(position));
  page.seek.style.setProperty("--fill", `${song.lengthMs > 0 ? Math.min(100, (position / song.lengthMs) * 100) : 0}%`);
}

function paint({ gap }) {
  if (!song || has("IDLE")) return;
  if (!seeking) {
    const position = song.lengthMs > 0 ? Math.min(clock.position(), song.lengthMs) : clock.position();
    showPosition(position);
    const second = Math.floor(position / 1000) * 1000;
    if (Number(page.seek.value) !== second) {
      page.seek.value = second;
      page.seek.setAttribute("aria-valuetext", clockText(second));
    }
  }
  page.interlude.classList.toggle("on", Boolean(gap));
}

function openSheet(name) {
  const next = body.dataset.sheet === name ? "" : name;
  body.dataset.sheet = next;
  for (const key of all("[data-sheet-key]")) {
    const open = key.dataset.sheetKey === next;
    key.setAttribute("aria-expanded", String(open));
    key.classList.toggle("on", open);
  }
  if (next) document.getElementById(next).focus({ preventScroll: true });
}

function openSearch(open) {
  searches++;
  page.search.hidden = !open;
  page.openSearch.setAttribute("aria-expanded", String(open));
  put(page.openSearch.querySelector("span"), open ? "닫기" : "곡 추가");
  page.openSearch.querySelector("use").setAttribute("href", open ? "#close" : "#plus");
  if (open) page.search.query.focus();
  else showFound(null);
}

function showFound(found) {
  page.found.hidden = !found;
  page.queue.hidden = Boolean(found);
  page.queueNote.hidden = Boolean(found);
  page.found.replaceChildren(...(found ?? []).map((track) => {
    const pick = element("button", "pick-track", ...trackRow(track, lengthOf(track)));
    pick.type = "button";
    pick.setAttribute("aria-label", `${track.title}, ${track.author ?? ""} 추가`);
    pick.addEventListener("click", async () => {
      if (pick.ariaBusy === "true") return;
      pick.ariaBusy = "true";
      const reply = await act("add", { text: track.id });
      pick.ariaBusy = null;
      if (reply.done) finishSearch();
    });
    return element("li", "", pick);
  }));
}

function finishSearch() {
  page.search.query.value = "";
  openSearch(false);
  page.openSearch.focus();
}

async function busy(button, text, work) {
  const label = button.textContent;
  button.ariaBusy = "true";
  button.disabled = true;
  put(button, text);
  try {
    return await work();
  } finally {
    button.ariaBusy = null;
    put(button, label);
    permit();
  }
}

const screen = new LyricScreen(document.getElementById("lyrics"), clock, {
  onFrame: paint,
  onPick: (positionMs) => act("seek", { number: Math.round(positionMs) }),
  endMs: () => song?.lengthMs ?? 0,
});

page.speeds.append(...SPEEDS.map((speed) => choice(speed, speed % 1 === 0 ? speed.toFixed(1) : String(speed), () => act("speed", { number: speed }))));

for (const button of all("[data-act]")) {
  button.addEventListener("click", () => {
    const action = button.dataset.act;
    if (button === page.aiShuffle) busy(button, "섞는 중", () => act(action));
    else act(action);
  });
}

page.repeat.addEventListener("click", () => act("repeat", { text: REPEATS[(REPEATS.indexOf(panel.repeat) + 1) % REPEATS.length] }));
page.equalizer.addEventListener("change", () => act("equalizer", { text: page.equalizer.value }));
page.whole.addEventListener("click", () => {
  whole = !whole;
  arrange();
});

page.seek.addEventListener("input", () => {
  seeking = true;
  showPosition(Number(page.seek.value));
  page.seek.setAttribute("aria-valuetext", clockText(Number(page.seek.value)));
});
page.seek.addEventListener("change", async () => {
  const positionMs = Number(page.seek.value);
  seeksSent++;
  const reply = await act("seek", { number: positionMs });
  seeksSent--;
  if (reply.done) clock.set({ positionMs, shiftMs: clock.shift, nudgeMs: clock.nudge, speed: clock.speed, paused: clock.paused });
  letGo();
});

function letGo() {
  if (seeksSent === 0) seeking = false;
}

for (const type of ["pointerup", "pointercancel", "blur"]) page.seek.addEventListener(type, () => setTimeout(letGo));

let volumeTimer = 0;
let volumeCheck = 0;

function checkVolume() {
  clearTimeout(volumeCheck);
  volumeCheck = setTimeout(() => showVolume(panel.volume, true), SETTLE_MS * 2);
}

page.volume.addEventListener("input", () => {
  volumeTouchedAt = performance.now();
  checkVolume();
  showVolume(Number(page.volume.value), false);
  if (volumeTimer) return;
  volumeTimer = setTimeout(() => {
    volumeTimer = 0;
    act("volume", { number: Number(page.volume.value) }).then(checkVolume);
  }, VOLUME_EVERY_MS);
});

page.leave.addEventListener("click", () => {
  clearTimeout(sureTimer);
  const sure = page.leave.classList.toggle("sure");
  put(page.leave, sure ? "정말 내보낼까요?" : "내보내기");
  if (!sure) {
    act("leave");
    return;
  }
  sureTimer = setTimeout(() => {
    page.leave.classList.remove("sure");
    put(page.leave, "내보내기");
  }, SURE_MS);
});

page.openSearch.addEventListener("click", () => openSearch(page.search.hidden));
page.search.addEventListener("submit", async (event) => {
  event.preventDefault();
  const text = page.search.query.value.trim();
  if (!text) return;
  const button = page.search.querySelector("button");
  if (button.ariaBusy === "true") return;
  const search = ++searches;
  const reply = await busy(button, "찾는 중", () => act("search", { text }));
  if (search !== searches) return;
  if (reply.found) showFound(reply.found);
  else if (reply.done) finishSearch();
  permit();
});

const bar = document.querySelector(".bar");
const order = document.querySelector(".order");
const loudness = document.querySelector(".volume");
const narrow = matchMedia("(max-width: 74.99rem)");
const phone = matchMedia("(max-width: 47.99rem), (max-width: 74.99rem) and (max-height: 34rem)");

function moveInto(parent, node, before) {
  if (node.parentElement !== parent) parent.insertBefore(node, before);
}

function settle() {
  const focused = document.activeElement;
  if (body.dataset.sheet) openSheet(body.dataset.sheet);
  if (narrow.matches) moveInto(document.getElementById("tuning"), loudness, document.getElementById("tuning").firstChild);
  else moveInto(bar, loudness, document.querySelector(".transport").nextSibling);
  if (phone.matches) moveInto(document.getElementById("queue"), order, document.querySelector(".heading").nextSibling);
  else moveInto(bar, order, bar.firstChild);
  if (focused === body) return;
  const sheet = focused.closest(".sheet")?.id;
  const closed = sheet === "queue" ? phone.matches : sheet === "tuning" && narrow.matches;
  (closed ? document.querySelector(`[data-sheet-key="${sheet}"]`) : focused).focus({ preventScroll: true });
}

settle();
narrow.addEventListener("change", settle);
phone.addEventListener("change", settle);

for (const key of all("[data-sheet-key]")) key.addEventListener("click", () => openSheet(key.dataset.sheetKey));

document.addEventListener("click", (event) => {
  if (!body.dataset.sheet || event.target.closest(".sheet, .bar, .notice")) return;
  event.preventDefault();
  event.stopPropagation();
  openSheet(body.dataset.sheet);
}, true);

document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && body.dataset.sheet) {
    const key = document.querySelector(`[data-sheet-key="${body.dataset.sheet}"]`);
    openSheet(body.dataset.sheet);
    key.focus();
    return;
  }
  if (event.ctrlKey || event.metaKey || event.altKey || event.target.closest("input, select, textarea, button, a")) return;
  const action = { " ": "toggle", ArrowLeft: "back", ArrowRight: "forward" }[event.key];
  if (!action || document.querySelector(`[data-act="${action}"]`).disabled) return;
  event.preventDefault();
  if (event.repeat && action === "toggle") return;
  act(action);
});

function remember(name, value) {
  try {
    if (value === undefined) return localStorage.getItem(`luffia.${name}`);
    localStorage.setItem(`luffia.${name}`, value);
  } catch {
    return null;
  }
  return value;
}

for (const button of all("[data-layer]")) {
  const name = button.dataset.layer;
  const apply = (shown) => {
    button.setAttribute("aria-checked", String(shown));
    body.classList.toggle(`hide-${name}`, !shown);
    screen.place();
  };
  apply(remember(name) !== "off");
  button.addEventListener("click", () => {
    const shown = button.getAttribute("aria-checked") !== "true";
    remember(name, shown ? "on" : "off");
    apply(shown);
  });
}

page.art.addEventListener("load", () => { page.art.hidden = false; });
page.art.addEventListener("error", () => { page.art.hidden = true; });

function widen(wide) {
  body.classList.toggle("wide", wide);
  put(page.fullscreen, wide ? "원래 크기" : "전체 화면");
}

page.fullscreen.addEventListener("click", () => {
  const wide = !body.classList.contains("wide");
  widen(wide);
  if (wide) document.documentElement.requestFullscreen?.().catch(() => {});
  else if (document.fullscreenElement) document.exitFullscreen();
});
document.addEventListener("fullscreenchange", () => widen(Boolean(document.fullscreenElement)));

async function keepAwake() {
  if (!song || has("IDLE") || clock.paused) {
    wakeLock?.release();
    return;
  }
  if (!("wakeLock" in navigator) || document.visibilityState !== "visible") return;
  if (wakeLock && !wakeLock.released) return;
  try {
    wakeLock = await navigator.wakeLock.request("screen");
  } catch {
    wakeLock = null;
  }
}

document.addEventListener("visibilitychange", keepAwake);
document.addEventListener("pointerdown", keepAwake);

bot.on("options", applyOptions);
bot.on("panel", applyPanel);
bot.on("song", (next) => {
  applySong(next);
  keepAwake();
});
bot.on("clock", (next) => {
  clock.set(next);
  applyClock();
  keepAwake();
});
let resting = null;
bot.on("connection", (up) => {
  if (connected && !up) resting = document.activeElement;
  connected = up;
  describe();
  permit();
  if (!up || !resting) return;
  if (document.activeElement === body) resting.focus({ preventScroll: true });
  resting = null;
});
bot.on("trouble", () => {
  if (song) return;
  put(page.heading, TROUBLE.heading);
  put(page.detail, TROUBLE.detail);
});
bot.on("end", () => {
  song = null;
  body.dataset.view = "alone";
  body.dataset.sheet = "";
  put(page.heading, EXPIRED.heading);
  put(page.detail, EXPIRED.detail);
  document.title = "Luffia 웹 조작판";
  wakeLock?.release();
});
bot.start();
