const LONGEST_PHRASE_MS = 9000;
const GAP_MS = 6000;
const EARLY_MS = 200;
const SLOWEST_LETTER_MS = 420;
const ANCHOR = 0.42;
const GLIDE_MS = 520;
const EASE = "cubic-bezier(.16, 1, .3, 1)";
const SMOOTH_WITHIN_MS = 300;
const SMOOTH_OVER_MS = 800;
const HANDS_OFF_MS = 5000;
const KANA = /[\u3040-\u30ff]/;
const REST = /^[♪♫♬\s]*$/;
const GAP_NAMES = { intro: "전주", interlude: "간주", outro: "후주" };
const still = matchMedia("(prefers-reduced-motion: reduce)");

export class PlayClock {
  constructor() {
    this.drift = 0;
    this.set({ positionMs: 0, paused: true });
  }

  set({ positionMs, shiftMs = 0, nudgeMs = 0, speed = 1, paused }) {
    const shown = this.at === undefined ? positionMs : this.position();
    const steady = this.paused === false && !paused && this.speed === speed;
    this.drift = steady && Math.abs(shown - positionMs) < SMOOTH_WITHIN_MS ? shown - positionMs : 0;
    this.base = positionMs;
    this.shift = shiftMs;
    this.nudge = nudgeMs;
    this.speed = speed;
    this.paused = paused;
    this.at = performance.now();
  }

  position() {
    if (this.paused) return this.base;
    const elapsed = performance.now() - this.at;
    return Math.max(0, this.base + elapsed * this.speed + this.drift * Math.max(0, 1 - elapsed / SMOOTH_OVER_MS));
  }

  moment() {
    const position = this.position();
    return { lyric: position + this.shift * this.speed, voice: position + this.nudge * this.speed };
  }

  positionOf(phrase) {
    if (phrase.marks) return Math.max(0, phrase.marks[0].ms - EARLY_MS - this.nudge * this.speed);
    return Math.max(0, phrase.startMs - this.shift * this.speed);
  }
}

function visualLength(text) {
  let length = 0;
  for (const letter of text) length += letter.codePointAt(0) < 0x2000 ? 0.56 : 1;
  return length;
}

function piecesOf({ text, marks, startMs, endMs }) {
  if (!marks) return [{ text, fromMs: startMs, toMs: Math.min(endMs, startMs + 600 + visualLength(text) * SLOWEST_LETTER_MS) }];
  const pieces = [];
  for (let i = 0; i + 1 < marks.length; i++) {
    if (marks[i + 1].at <= marks[i].at) continue;
    const from = pieces.length === 0 ? 0 : marks[i].at;
    pieces.push({ text: text.slice(from, marks[i + 1].at), fromMs: marks[i].ms, toMs: marks[i + 1].ms });
  }
  pieces[pieces.length - 1].text += text.slice(marks[marks.length - 1].at);
  return pieces;
}

export function itemsOf(lines) {
  const items = [];
  let quietFrom = 0;
  lines.forEach((line, i) => {
    if (REST.test(line.text)) return;
    const next = lines[i + 1];
    const limit = line.timeMs + LONGEST_PHRASE_MS;
    const lasting = next && (REST.test(next.text) || next.timeMs <= limit + GAP_MS);
    if (line.timeMs - quietFrom > GAP_MS) items.push({ gap: items.length === 0 ? "intro" : "interlude", startMs: quietFrom });
    const phrase = { ...line, startMs: line.timeMs, endMs: lasting ? next.timeMs : limit };
    phrase.pieces = piecesOf(phrase);
    items.push(phrase);
    quietFrom = phrase.endMs;
  });
  if (items.length > 0) items.push({ gap: "outro", startMs: quietFrom });
  return items;
}

function started(item, moment) {
  return item.marks ? moment.voice >= item.marks[0].ms - EARLY_MS : moment.lyric >= item.startMs;
}

export function indexAt(items, moment) {
  let index = items.length - 1;
  while (index > 0 && !started(items[index], moment)) index--;
  return index;
}

export function clockText(ms) {
  const seconds = Math.max(0, Math.floor(ms / 1000));
  const minutes = Math.floor(seconds / 60);
  const rest = String(seconds % 60).padStart(2, "0");
  return minutes < 60 ? `${minutes}:${rest}` : `${Math.floor(minutes / 60)}:${String(minutes % 60).padStart(2, "0")}:${rest}`;
}

export function element(tag, className, ...content) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  node.append(...content.filter((part) => part !== null && part !== undefined));
  return node;
}

function signature({ text, pronunciation, translation, marks }) {
  return JSON.stringify([text, pronunciation, translation, marks]);
}

export class LyricScreen {
  constructor(root, clock, { onFrame = () => {}, onPick = null, endMs = () => 0 } = {}) {
    this.root = root;
    this.clock = clock;
    this.onFrame = onFrame;
    this.onPick = onPick;
    this.endMs = endMs;
    this.list = element("ol", "lines");
    this.items = [];
    this.nodes = [];
    this.index = -1;
    this.whole = false;
    this.pickable = false;
    this.touchedAt = -HANDS_OFF_MS;
    root.classList.add("lyrics");
    root.replaceChildren(this.list);
    for (const type of ["wheel", "touchmove", "pointerdown", "keydown"]) {
      root.addEventListener(type, () => { this.touchedAt = performance.now(); }, { passive: true });
    }
    new ResizeObserver(() => this.place()).observe(root);
    document.fonts?.addEventListener("loadingdone", () => this.place());
    const frame = () => {
      this.render();
      requestAnimationFrame(frame);
    };
    requestAnimationFrame(frame);
  }

  setLines(lines, timed = true, sameSong = false) {
    const items = timed ? itemsOf(lines) : lines.filter((line) => line.text).map((line) => ({ ...line, startMs: 0, endMs: 0, pieces: [{ text: line.text }] }));
    const same = items.length === this.items.length && this.timed === timed
      && items.every((item, i) => item.gap === this.items[i].gap && item.text === this.items[i].text);
    const old = this.items;
    this.items = items;
    this.timed = timed;
    if (same) {
      items.forEach((item, i) => {
        if (!item.gap && signature(item) !== signature(old[i])) this.fill(this.nodes[i], item);
      });
      this.place();
      return;
    }
    const top = sameSong ? this.root.scrollTop : 0;
    const focusedAt = sameSong ? this.nodes.findIndex((node) => node.contains(document.activeElement)) : -1;
    this.index = -1;
    this.nodes = items.map((item, i) => this.node(item, i));
    this.list.replaceChildren(...this.nodes);
    this.root.scrollTop = top;
    if (focusedAt >= 0) this.nodes[Math.min(focusedAt, this.nodes.length - 1)]?.querySelector(".pick")?.focus({ preventScroll: true });
    this.render();
  }

  node(item, index) {
    const node = element("li", item.gap ? "line gap" : "line");
    node.dataset.when = "next";
    if (item.gap) return node;
    const pick = element("button", "pick");
    pick.type = "button";
    pick.addEventListener("click", () => {
      if (String(getSelection())) return;
      this.onPick?.(this.clock.positionOf(this.items[index]));
    });
    node.append(pick);
    this.fill(node, item);
    return node;
  }

  fill(node, item) {
    node.style.setProperty("--length", Math.max(6, visualLength(item.text)).toFixed(1));
    const original = element("span", "original", ...item.pieces.map((piece) => element("span", "piece", piece.text)));
    if (KANA.test(item.text)) original.lang = "ja";
    const pick = node.querySelector(".pick");
    pick.replaceChildren(original);
    if (item.pronunciation) pick.append(element("span", "pronunciation", element("span", "piece", item.pronunciation)));
    if (item.translation) pick.append(element("span", "translation", item.translation));
    this.reachable(node);
  }

  reachable(node) {
    const pick = node.querySelector(".pick");
    if (!pick) return;
    pick.disabled = !this.pickable || !this.timed;
    pick.tabIndex = this.whole ? 0 : -1;
  }

  allowPicking(pickable) {
    if (this.pickable === pickable) return;
    this.pickable = pickable;
    this.nodes.forEach((node) => this.reachable(node));
  }

  showWhole(whole) {
    if (this.whole === whole) return;
    this.whole = whole;
    this.root.classList.toggle("whole", whole);
    if (whole) this.root.tabIndex = 0;
    else this.root.removeAttribute("tabindex");
    this.nodes.forEach((node) => this.reachable(node));
    this.touchedAt = -HANDS_OFF_MS;
    if (whole) this.follow("instant");
    else {
      this.root.scrollTop = 0;
      this.place();
    }
  }

  follow(behavior) {
    let at = this.index;
    while (this.items[at]?.gap) at++;
    const node = this.nodes[at] ?? this.nodes[this.index - 1];
    if (!node || performance.now() - this.touchedAt < HANDS_OFF_MS) return;
    this.root.scrollTo({ top: node.offsetTop - this.root.clientHeight * ANCHOR, behavior: still.matches ? "instant" : behavior });
  }

  place() {
    const node = this.nodes[this.index];
    if (this.whole || !node) return;
    const middle = node.offsetTop + node.offsetHeight / 2;
    this.list.style.transform = `translateY(${Math.round(this.root.clientHeight * ANCHOR - middle)}px)`;
  }

  move(index) {
    const glide = this.index >= 0 && !this.whole && !still.matches && document.visibilityState === "visible";
    const before = glide ? this.look() : null;
    this.index = index;
    this.nodes.forEach((node, i) => {
      const when = i < index ? "past" : i === index ? "now" : "next";
      if (node.dataset.when !== when) node.dataset.when = when;
      if (when === "now") node.setAttribute("aria-current", "true");
      else node.removeAttribute("aria-current");
    });
    if (this.whole) {
      this.follow("smooth");
      return;
    }
    this.place();
    if (glide) this.glide(before);
  }

  look() {
    const seen = new Map();
    const frame = this.root.getBoundingClientRect();
    for (const node of this.nodes) {
      const box = node.getBoundingClientRect();
      if (box.height > 0 && box.bottom > frame.top && box.top < frame.bottom) {
        seen.set(node, { middle: box.top + box.height / 2, size: parseFloat(getComputedStyle(node).fontSize) });
      }
    }
    return seen;
  }

  glide(before) {
    for (const node of before.keys()) node.getAnimations().forEach((animation) => animation.cancel());
    const after = this.look();
    for (const [node, now] of after) {
      const old = before.get(node);
      const from = old
        ? { transform: `translateY(${old.middle - now.middle}px) scale(${old.size / now.size})` }
        : { opacity: 0 };
      node.animate([from, { transform: "none" }], { duration: GLIDE_MS, easing: EASE });
    }
  }

  render() {
    if (this.items.length > 0 && this.timed) {
      const moment = this.clock.moment();
      const index = indexAt(this.items, moment);
      if (index !== this.index) this.move(index);
      const item = this.items[index];
      if (item.gap) this.countDown(this.nodes[index], item, index, moment);
      else this.sing(this.nodes[index], item, moment);
    }
    this.onFrame(this.view());
  }

  view() {
    const item = this.items[this.index];
    return { gap: item?.gap ?? null };
  }

  countDown(node, item, index, moment) {
    const next = this.items[index + 1];
    const leftMs = next
      ? (next.marks ? next.marks[0].ms - moment.voice : next.startMs - moment.lyric)
      : this.endMs() - this.clock.position();
    const seconds = Math.ceil(leftMs / 1000 / this.clock.speed);
    const text = seconds > 0 ? `${GAP_NAMES[item.gap]} ${seconds}초` : GAP_NAMES[item.gap];
    if (node.textContent !== text) node.textContent = text;
  }

  sing(node, item, moment) {
    const now = item.marks ? moment.voice : moment.lyric;
    const originals = node.querySelectorAll(".original .piece");
    let sung = 0;
    let total = 0;
    item.pieces.forEach((piece, i) => {
      const share = Math.min(1, Math.max(0, (now - piece.fromMs) / Math.max(1, piece.toMs - piece.fromMs)));
      const length = visualLength(piece.text);
      sung += share * length;
      total += length;
      paint(originals[i], share);
    });
    const spoken = node.querySelector(".pronunciation .piece");
    if (spoken) paint(spoken, sung / Math.max(1, total));
  }
}

function paint(node, share) {
  const value = `${(share * 100).toFixed(1)}%`;
  if (node.shownShare === value) return;
  node.shownShare = value;
  node.style.setProperty("--sung", value);
}
