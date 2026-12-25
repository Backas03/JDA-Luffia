import { PlayClock, indexAt, itemsOf } from "./screen.js";

const JUMP_MS = 10000;
const STEP_MS = 500;
const LINE_RESTART_MS = 1500;
const INTERLUDE_LEAD_MS = 2000;
const DONE = { done: true };

const refused = (notice) => ({ done: false, notice });

export const SONGS = [
  {
    status: "LYRICS", title: "ミュートの向こう", author: "Hazuki", artwork: "/assets/cover-city.svg", color: "#c47d8b", lengthMs: 62000,
    lines: [
      { timeMs: 2500, text: "真夜中の通話に ひとつ灯りがともる", pronunciation: "마요나카노 츠우와니 히토츠 아카리가 토모루", translation: "한밤중 통화방에 불빛 하나가 켜져" },
      { timeMs: 7600, text: "「まだ起きてる？」って 君の声がした", pronunciation: "마다 오키테루? 테 키미노 코에가 시타", translation: "\"아직 안 자?\" 하고 네 목소리가 들렸어" },
      { timeMs: 12600, text: "同じ曲を選んで 同じところで笑う", pronunciation: "오나지 쿄쿠오 에란데 오나지 토코로데 와라우", translation: "같은 노래를 골라서 같은 데서 웃어" },
      { timeMs: 17600, text: "離れた部屋が 少しだけ近くなる", pronunciation: "하나레타 헤야가 스코시다케 치카쿠 나루", translation: "떨어져 있는 방이 조금 가까워져" },
      { timeMs: 22600, text: "" },
      { timeMs: 34000, text: "歌おう 歌詞は見えてるから", pronunciation: "우타오우 카시와 미에테루카라", translation: "노래하자, 가사는 보이니까" },
      { timeMs: 38800, text: "音を外しても 誰も切らないから", pronunciation: "오토오 하즈시테모 다레모 키라나이카라", translation: "음이 빗나가도 아무도 안 끊으니까" },
      { timeMs: 43600, text: "朝が来るまで あとひとつだけ", pronunciation: "아사가 쿠루마데 아토 히토츠다케", translation: "아침이 올 때까지 딱 하나만 더" },
      { timeMs: 48400, text: "そう言って もう五曲目", pronunciation: "소오 잇테 모오 고쿄쿠메", translation: "그렇게 말하고 벌써 다섯 곡째" },
      { timeMs: 53400, text: "" },
    ],
  },
  {
    status: "LYRICS", title: "비 오는 날의 통화", author: "모노", artwork: "/assets/cover-bars.svg", color: "#5f9488", lengthMs: 40000,
    lines: [
      { timeMs: 2500, text: "창밖엔 비가 오고 너는 마이크를 켜" },
      { timeMs: 7000, text: "빗소리가 노래보다 조금 더 크게 들려" },
      { timeMs: 11500, text: "끄지 말고 그대로 두자고 네가 말해" },
      { timeMs: 16000, text: "이 노래엔 비가 어울린다고" },
      { timeMs: 21000, text: "우산도 없이 한참을 걸어온 사람처럼" },
      { timeMs: 25500, text: "우리는 젖은 채로 웃고 있어" },
      { timeMs: 30500, text: "한 곡만 더, 비가 그칠 때까지" },
      { timeMs: 35000, text: "" },
    ],
  },
  {
    status: "LYRICS", title: "Slow Morning", author: "June Park", artwork: "/assets/cover-rings.svg", color: "#c79b55", lengthMs: 36000,
    lines: [
      { timeMs: 2500, text: "The kettle hums before I do", translation: "나보다 주전자가 먼저 흥얼거려" },
      { timeMs: 7000, text: "You left your light on, so I knew", translation: "네 불이 켜져 있어서 알았어" },
      { timeMs: 11500, text: "Nobody hurried, nobody spoke", translation: "아무도 서두르지 않고, 아무 말도 없었지" },
      { timeMs: 16000, text: "We let the quiet finish the joke", translation: "농담의 끝은 고요함에 맡겨 뒀어" },
      { timeMs: 21000, text: "Slow morning, stay a while", translation: "느린 아침아, 조금만 더 있어 줘" },
      { timeMs: 26000, text: "I can hear you smile", translation: "네가 웃는 게 들려" },
      { timeMs: 30500, text: "" },
    ],
  },
  {
    status: "LYRICS", title: "ナイトバス", author: "Hazuki", artwork: "/assets/cover-peaks.svg", color: "#7f9cc0", lengthMs: 27000,
    lines: [
      { timeMs: 2500, text: "最終のバスは 空のまま走る", pronunciation: "사이슈우노 바스와 카라노 마마 하시루", translation: "막차는 텅 빈 채로 달려" },
      { timeMs: 7500, text: "窓に映るのは ぼくと街灯だけ", pronunciation: "마도니 우츠루노와 보쿠토 가이토오다케", translation: "창에 비치는 건 나와 가로등뿐" },
      { timeMs: 12500, text: "イヤホンの片方 きみの声が残る", pronunciation: "이야혼노 카타호오 키미노 코에가 노코루", translation: "이어폰 한쪽에 네 목소리가 남아" },
      { timeMs: 17500, text: "次で降りるのに 次が来なければいい", pronunciation: "츠기데 오리루노니 츠기가 코나케레바 이이", translation: "다음에 내리는데, 다음이 안 왔으면 좋겠어" },
      { timeMs: 23000, text: "" },
    ],
  },
  {
    status: "LYRICS", title: "窓辺のラジオ", author: "深夜便", artwork: "/assets/cover-slant.svg", color: "#8d82b3", lengthMs: 26000,
    lines: [
      { timeMs: 2500, text: "窓辺のラジオが 小さく鳴いてる", pronunciation: "마도베노 라지오가 치이사쿠 나이테루", translation: "창가의 라디오가 작게 울고 있어" },
      { timeMs: 7500, text: "知らない国の 天気予報", pronunciation: "시라나이 쿠니노 텐키요호오", translation: "모르는 나라의 일기예보" },
      { timeMs: 12000, text: "明日はきっと 晴れるらしい", pronunciation: "아시타와 킷토 하레루라시이", translation: "내일은 분명 맑을 거래" },
      { timeMs: 16500, text: "きみの街も 晴れますように", pronunciation: "키미노 마치모 하레마스요오니", translation: "네가 사는 동네도 맑기를" },
      { timeMs: 21500, text: "" },
    ],
  },
];

const named = (entries) => entries.map(([id, name]) => ({ id, name }));

const OPTIONS = {
  maxVolume: 200,
  equalizers: named([["NORMAL", "일반"], ["BASS_BOOST", "저음 강조"], ["TREBLE_BOOST", "고음 강조"], ["VOCAL_BOOST", "보컬 강조"], ["ACOUSTIC", "어쿠스틱"]]),
  karaokeModes: named([["OFF", "끄기"], ["ECHO", "에코"], ["VOCAL_REMOVE", "보컬 제거"]]),
};

export class DemoBot {
  constructor() {
    this.clock = new PlayClock();
    this.listeners = {};
    this.playing = 0;
    this.upcoming = [3, 1, 2, 4];
    this.panel = {
      allowed: true, channel: "새벽 통화방", seekable: true, previous: true, volume: 45, equalizer: "VOCAL_BOOST",
      karaoke: "OFF", repeat: "REPEAT_ALL", autoplay: true, offsetMs: 0,
    };
    this.state = { positionMs: 0, shiftMs: 0, nudgeMs: 0, speed: 1, paused: false };
  }

  on(name, listener) {
    this.listeners[name] = listener;
  }

  tell(name, data) {
    this.listeners[name]?.(data);
  }

  start(positionMs = 0, paused = false) {
    this.tell("options", OPTIONS);
    this.tellPanel();
    this.play(this.playing, positionMs, paused);
    setInterval(() => {
      if (this.clock.position() < SONGS[this.playing].lengthMs) return;
      if (this.panel.repeat === "REPEAT_CURRENT") this.play(this.playing);
      else this.next();
    }, 250);
  }

  tellPanel() {
    const queue = this.upcoming.map((index) => {
      const { title, author, artwork, lengthMs } = SONGS[index];
      return { id: String(index), title, author, artwork, lengthMs, auto: false };
    });
    this.tell("panel", { ...this.panel, queue, queued: queue.length });
  }

  play(index, positionMs = 0, paused = false) {
    this.playing = index;
    this.items = itemsOf(SONGS[index].lines);
    this.state = { ...this.state, positionMs, paused };
    this.clock.set(this.state);
    this.tell("song", { ...SONGS[index], clock: this.state });
  }

  sync(change) {
    this.state = { ...this.state, positionMs: this.clock.position(), ...change };
    this.clock.set(this.state);
    this.tell("clock", this.state);
  }

  seek(positionMs) {
    this.sync({ positionMs: Math.min(Math.max(0, positionMs), SONGS[this.playing].lengthMs - 1000) });
    return DONE;
  }

  next() {
    const next = this.upcoming.shift() ?? (this.playing + 1) % SONGS.length;
    this.upcoming.push(this.playing);
    this.play(next);
    this.tellPanel();
    return DONE;
  }

  previous() {
    const last = this.upcoming.pop() ?? (this.playing + SONGS.length - 1) % SONGS.length;
    this.upcoming.unshift(this.playing);
    this.play(last);
    this.tellPanel();
    return DONE;
  }

  line(step) {
    const moment = this.clock.moment();
    const at = indexAt(this.items, moment);
    const now = this.items[at];
    if (step < 0 && !now.gap && moment.lyric - now.startMs > LINE_RESTART_MS) return this.seek(this.clock.positionOf(now));
    const rest = step < 0 ? this.items.slice(0, at).reverse() : this.items.slice(at + 1);
    const target = rest.find((item) => !item.gap);
    if (!target) return refused(step < 0 ? "이전 줄이 없어요" : "다음 줄이 없어요");
    return this.seek(this.clock.positionOf(target));
  }

  jump() {
    const at = indexAt(this.items, this.clock.moment());
    if (!this.items[at].gap) return refused("지금은 간주가 아니에요");
    if (this.items[at].gap === "outro") return this.next();
    const target = this.clock.positionOf(this.items[at + 1]) - INTERLUDE_LEAD_MS;
    return target > this.clock.position() ? this.seek(target) : refused("지금은 간주가 아니에요");
  }

  change(settings) {
    Object.assign(this.panel, settings);
    this.tellPanel();
    return DONE;
  }

  shift(byMs) {
    const offsetMs = this.panel.offsetMs + byMs;
    this.sync({ shiftMs: offsetMs, nudgeMs: offsetMs });
    return this.change({ offsetMs });
  }

  shuffle(notice) {
    if (this.upcoming.length < 2) return refused("셔플하려면 대기열에 2곡 이상 있어야 해요");
    this.upcoming.reverse();
    this.tellPanel();
    return { done: true, notice };
  }

  drop(id) {
    this.upcoming = this.upcoming.filter((index) => String(index) !== id);
    this.tellPanel();
    return DONE;
  }

  async act(action, { text, number } = {}) {
    switch (action) {
      case "toggle": this.sync({ paused: !this.state.paused }); return DONE;
      case "speed": this.sync({ speed: number }); return DONE;
      case "next": return this.next();
      case "previous": return this.previous();
      case "seek": return this.seek(number);
      case "back": return this.seek(this.clock.position() - JUMP_MS);
      case "forward": return this.seek(this.clock.position() + JUMP_MS);
      case "previous-line": return this.line(-1);
      case "next-line": return this.line(1);
      case "interlude": return this.jump();
      case "volume": return this.change({ volume: number });
      case "equalizer": return this.change({ equalizer: text });
      case "karaoke": return this.change({ karaoke: text });
      case "repeat": return this.change({ repeat: text });
      case "autoplay": return this.change({ autoplay: !this.panel.autoplay });
      case "lyrics-later": return this.shift(-STEP_MS);
      case "lyrics-earlier": return this.shift(STEP_MS);
      case "remove": return this.drop(text);
      case "shuffle": return this.shuffle("대기열을 섞었어요");
      case "ai-shuffle": return this.shuffle("비슷한 곡끼리 이어지게 섞었어요");
      default: return refused("미리보기에서는 쓸 수 없어요");
    }
  }
}
