import { LyricScreen, PlayClock } from "./screen.js";
import { DemoBot } from "./demo.js";

const HINT = "소리 없는 미리보기예요";
const NOTICE_MS = 2500;

const find = (name) => document.querySelector(`[data-${name}]`);
const notice = find("notice");
const play = document.querySelector('[data-act="toggle"]');
const bot = new DemoBot();
const clock = new PlayClock();
let song = null;
let noticeTimer = 0;

function tell(text) {
  clearTimeout(noticeTimer);
  notice.textContent = text;
  noticeTimer = setTimeout(() => { notice.textContent = HINT; }, NOTICE_MS);
}

function showPlaying() {
  play.setAttribute("aria-label", clock.paused ? "재생" : "일시정지");
  play.querySelector("use").setAttribute("href", clock.paused ? "#play" : "#pause");
}

const screen = new LyricScreen(document.getElementById("hero-lyrics"), clock, {
  onPick: (positionMs) => bot.act("seek", { number: positionMs }),
  endMs: () => song?.lengthMs ?? 0,
});
screen.allowPicking(true);

bot.on("song", (next) => {
  song = next;
  clock.set(next.clock);
  document.documentElement.style.setProperty("--album", next.color);
  find("title").textContent = next.title;
  find("author").textContent = next.author;
  find("art").src = next.artwork;
  screen.setLines(next.lines);
  showPlaying();
});
bot.on("clock", (next) => {
  clock.set(next);
  showPlaying();
});

for (const button of document.querySelectorAll("[data-act]")) {
  button.addEventListener("click", async () => {
    const reply = await bot.act(button.dataset.act);
    if (reply.notice) tell(reply.notice);
  });
}

for (const button of document.querySelectorAll(".copy")) {
  button.addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText(button.parentElement.querySelector("code").textContent);
      button.textContent = "복사했어요";
    } catch {
      button.textContent = "직접 선택해 주세요";
    }
    setTimeout(() => { button.textContent = "복사"; }, NOTICE_MS);
  });
}

bot.start(2500, matchMedia("(prefers-reduced-motion: reduce)").matches);
