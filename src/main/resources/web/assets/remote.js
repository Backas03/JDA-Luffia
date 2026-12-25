const RETRY_MS = 3000;
const LONGEST_RETRY_MS = 30000;
const TROUBLE_AFTER = 3;
const PROBE_MS = 5000;
const REPLY_MS = 30000;
const SILENCE_MS = 15000;
const EVENTS = ["options", "panel", "song", "clock"];
const TROUBLES = {
  403: "이 화면에서는 조작할 수 없어요",
  404: "이 링크는 끝났어요",
};

export class RemoteBot {
  constructor(address) {
    this.address = address;
    this.listeners = {};
    this.heardAt = 0;
    this.failures = 0;
  }

  on(name, listener) {
    this.listeners[name] = listener;
  }

  tell(name, data) {
    this.listeners[name]?.(data);
  }

  start() {
    this.connect();
    setInterval(() => {
      if (this.events && performance.now() - this.heardAt > SILENCE_MS) this.reconnect();
    }, 1000);
  }

  connect() {
    const events = new EventSource(`${this.address}/events`);
    this.events = events;
    this.heardAt = performance.now();
    for (const name of EVENTS) {
      events.addEventListener(name, (event) => {
        this.heardAt = performance.now();
        this.failures = 0;
        this.tell("connection", true);
        this.tell(name, JSON.parse(event.data));
      });
    }
    events.addEventListener("end", () => this.finish());
    events.addEventListener("error", () => this.reconnect());
  }

  close() {
    this.events?.close();
    this.events = null;
  }

  finish() {
    this.close();
    this.tell("end");
  }

  async reconnect() {
    this.close();
    this.failures++;
    this.tell("connection", false);
    if (this.failures >= TROUBLE_AFTER) this.tell("trouble");
    const ended = await fetch(`${this.address}/events`, { method: "HEAD", cache: "no-store", signal: AbortSignal.timeout(PROBE_MS) }).then((answer) => answer.status === 404, () => false);
    if (ended) this.finish();
    else setTimeout(() => this.connect(), Math.min(LONGEST_RETRY_MS, RETRY_MS * this.failures));
  }

  async act(action, command = {}) {
    try {
      const answer = await fetch(`${this.address}/act`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action, ...command }),
        signal: AbortSignal.timeout(REPLY_MS),
      });
      if (answer.ok) return await answer.json();
      return { done: false, notice: TROUBLES[answer.status] ?? "지금은 할 수 없어요. 잠시 후 다시 눌러 주세요" };
    } catch {
      return { done: false, notice: "봇에 연결하지 못했어요. 인터넷 연결을 확인해 주세요" };
    }
  }
}
