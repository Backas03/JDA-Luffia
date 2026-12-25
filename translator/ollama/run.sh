#!/bin/bash
[ -f "${HOME}/.config/ai-server.env" ] && . "${HOME}/.config/ai-server.env"
export PATH="/usr/local/bin:${PATH}"
export OLLAMA_HOST="${OLLAMA_HOST:-0.0.0.0:11434}"
export OLLAMA_CONTEXT_LENGTH="${OLLAMA_CONTEXT_LENGTH:-8192}"
export OLLAMA_KEEP_ALIVE="${OLLAMA_KEEP_ALIVE:--1}"
export OLLAMA_NUM_PARALLEL="${OLLAMA_NUM_PARALLEL:-1}"
export OLLAMA_MAX_LOADED_MODELS="${OLLAMA_MAX_LOADED_MODELS:-1}"
export OLLAMA_FLASH_ATTENTION="${OLLAMA_FLASH_ATTENTION:-1}"
export OLLAMA_KV_CACHE_TYPE="${OLLAMA_KV_CACHE_TYPE:-q8_0}"
export LLAMA_ARG_CACHE_RAM="${LLAMA_ARG_CACHE_RAM:-2048}"
export OLLAMA_PRELOAD_MODEL="${OLLAMA_PRELOAD_MODEL:-gemma4:12b}"
export WHISPER_ENABLED="${WHISPER_ENABLED:-1}"
export WHISPER_CPP_DIR="${WHISPER_CPP_DIR:-${HOME}/whisper.cpp}"
export WHISPER_BIN="${WHISPER_BIN:-${WHISPER_CPP_DIR}/build/bin/whisper-server}"
export WHISPER_MODEL="${WHISPER_MODEL:-${WHISPER_CPP_DIR}/models/ggml-large-v3-turbo-q8_0.bin}"
export WHISPER_HOST="${WHISPER_HOST:-0.0.0.0}"
export WHISPER_PORT="${WHISPER_PORT:-8178}"
export WHISPER_INFERENCE_PATH="${WHISPER_INFERENCE_PATH:-/v1/audio/transcriptions}"
export WHISPER_ARGS="${WHISPER_ARGS--fa}"
export TTS_ENABLED="${TTS_ENABLED:-0}"
export TTS_ENGINE="${TTS_ENGINE:-qwen}"
export TTS_DIR="${TTS_DIR:-${HOME}/qwentts.cpp}"
export TTS_BIN="${TTS_BIN:-${TTS_DIR}/build/tts-server}"
export TTS_MODEL="${TTS_MODEL:-${TTS_DIR}/models/qwen-talker-0.6b-customvoice-Q8_0.gguf}"
export TTS_CODEC="${TTS_CODEC:-${TTS_DIR}/models/qwen-tokenizer-12hz-Q8_0.gguf}"
export TTS_HOST="${TTS_HOST:-0.0.0.0}"
export TTS_PORT="${TTS_PORT:-8179}"
export TTS_DEVICE="${TTS_DEVICE:-Vulkan0}"
export TTS_LANG="${TTS_LANG:-Korean}"
export TTS_ARGS="${TTS_ARGS-}"
export TTS_CLONE_ENABLED="${TTS_CLONE_ENABLED:-0}"
export TTS_CLONE_MODEL="${TTS_CLONE_MODEL:-${TTS_DIR}/models/qwen-talker-0.6b-base-Q8_0.gguf}"
export TTS_CLONE_PORT="${TTS_CLONE_PORT:-8180}"
export SUPERTONIC_DIR="${SUPERTONIC_DIR:-${HOME}/supertonic}"
export SUPERTONIC_ARGS="${SUPERTONIC_ARGS---voice M1 --threads 4 --steps 8}"
export ALIGN_ENABLED="${ALIGN_ENABLED:-0}"
export ALIGN_DIR="${ALIGN_DIR:-${HOME}/vocalrc-align}"
export ALIGN_MODEL="${ALIGN_MODEL:-models/stage10000}"
export ALIGN_HOST="${ALIGN_HOST:-0.0.0.0}"
export ALIGN_PORT="${ALIGN_PORT:-8788}"
export ALIGN_DEVICE="${ALIGN_DEVICE:-cuda}"
export ALIGN_ARGS="${ALIGN_ARGS---align-only --batch-size 1}"
SESSION="${AI_SERVER_TMUX_SESSION:-ai-server}"
SCRIPT="$(cd "$(dirname "$0")" && pwd)/$(basename "$0")"
OLLAMA_ENV=(OLLAMA_HOST OLLAMA_CONTEXT_LENGTH OLLAMA_KEEP_ALIVE OLLAMA_NUM_PARALLEL OLLAMA_MAX_LOADED_MODELS
  OLLAMA_FLASH_ATTENTION OLLAMA_KV_CACHE_TYPE LLAMA_ARG_CACHE_RAM)
WHISPER_ENV=(WHISPER_CPP_DIR WHISPER_BIN WHISPER_MODEL WHISPER_HOST WHISPER_PORT WHISPER_INFERENCE_PATH WHISPER_ARGS)
TTS_ENV=(TTS_DIR TTS_BIN TTS_MODEL TTS_CODEC TTS_HOST TTS_PORT TTS_DEVICE TTS_LANG TTS_ARGS TTS_CLONE_MODEL TTS_CLONE_PORT
  TTS_ENGINE SUPERTONIC_DIR SUPERTONIC_ARGS)
ALIGN_ENV=(ALIGN_DIR ALIGN_MODEL ALIGN_HOST ALIGN_PORT ALIGN_DEVICE ALIGN_ARGS)
PRELOAD_ENV=(OLLAMA_HOST OLLAMA_PRELOAD_MODEL)

serve() {
  if systemctl is-active --quiet ollama 2>/dev/null; then
    echo "ollama systemd service is running. stop it first: sudo systemctl disable --now ollama"
    return 1
  fi
  ollama serve
}

ollama_ready() {
  curl -sf --max-time 2 "$1/api/version" >/dev/null 2>&1
}

preload_llm() {
  local model="${OLLAMA_PRELOAD_MODEL}" port url response status line
  [ "${model}" = "0" ] && return 0
  if ! command -v curl >/dev/null 2>&1; then
    echo "curl not found. starting ASR without loading ${model} first."
    return 0
  fi
  port="$(port_of "${OLLAMA_HOST}" 11434)"
  url="http://127.0.0.1:${port}"
  echo "loading ${model} on ollama before ASR so the LLM takes its VRAM first ..."
  for _ in $(seq 1 60); do
    ollama_ready "${url}" && break
    sleep 2
  done
  if ! ollama_ready "${url}"; then
    echo "ollama did not answer at ${url} within 120s. starting ASR without loading ${model} first."
    return 0
  fi
  response="$(curl -sS --max-time 600 -w '\n%{http_code}' "${url}/api/generate" -d "{\"model\":\"${model}\"}")"
  status="$(printf '%s\n' "${response}" | tail -n 1)"
  if [ "${status}" != "200" ]; then
    echo "loading ${model} failed (HTTP ${status}): $(printf '%s\n' "${response}" | sed '$d')"
    echo "starting ASR anyway. set OLLAMA_PRELOAD_MODEL to the model the bot uses, or 0 to skip."
    return 0
  fi
  line="$(OLLAMA_HOST="127.0.0.1:${port}" ollama ps 2>/dev/null | awk -v m="${model}" 'NR > 1 && ($1 == m || $1 == m ":latest")')"
  case "${line}" in
    *"100% GPU"*) echo "${model} is 100% on GPU." ;;
    *) echo "WARNING: ${model} is not fully on GPU (${line:-not in ollama ps}). ASR only gets what is left. check: rocm-smi --showmeminfo vram" ;;
  esac
}

serve_whisper() {
  if ! command -v "${WHISPER_BIN}" >/dev/null 2>&1; then
    echo "${WHISPER_BIN} not found. build whisper.cpp with Vulkan (needs libvulkan-dev and glslc):"
    echo "  git clone https://github.com/ggml-org/whisper.cpp '${WHISPER_CPP_DIR}' && cd '${WHISPER_CPP_DIR}' && cmake -B build -DGGML_VULKAN=1 -DCMAKE_BUILD_TYPE=Release && cmake --build build --config Release -j 16"
    return 1
  fi
  if [ ! -f "${WHISPER_MODEL}" ]; then
    echo "${WHISPER_MODEL} not found. download it:"
    echo "  sh '${WHISPER_CPP_DIR}/models/download-ggml-model.sh' large-v3-turbo-q8_0"
    return 1
  fi
  preload_llm
  "${WHISPER_BIN}" -m "${WHISPER_MODEL}" --host "${WHISPER_HOST}" --port "${WHISPER_PORT}" \
    --inference-path "${WHISPER_INFERENCE_PATH}" ${WHISPER_ARGS}
}

serve_tts() {
  local model="$1" port="$2"
  if [ ! -x "${TTS_BIN}" ]; then
    echo "${TTS_BIN} not found. build qwentts.cpp with Vulkan (needs libvulkan-dev, glslc and spirv-headers):"
    echo "  git clone --recurse-submodules https://github.com/ServeurpersoCom/qwentts.cpp '${TTS_DIR}' && cd '${TTS_DIR}' && cmake -B build -DGGML_VULKAN=ON -DCMAKE_BUILD_TYPE=Release && cmake --build build --config Release -j 16"
    return 1
  fi
  if [ ! -f "${model}" ] || [ ! -f "${TTS_CODEC}" ]; then
    echo "${model} or ${TTS_CODEC} not found. download both from https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF"
    return 1
  fi
  preload_llm
  "${TTS_BIN}" --model "${model}" --codec "${TTS_CODEC}" --device "${TTS_DEVICE}" \
    --host "${TTS_HOST}" --port "${port}" --lang "${TTS_LANG}" ${TTS_ARGS}
}

serve_supertonic() {
  if [ ! -x "${SUPERTONIC_DIR}/.venv/bin/python" ] || [ ! -f "${SUPERTONIC_DIR}/server.py" ]; then
    echo "${SUPERTONIC_DIR}/.venv/bin/python or ${SUPERTONIC_DIR}/server.py not found. copy translator/tts there and install:"
    echo "  cd '${SUPERTONIC_DIR}' && uv venv .venv && uv pip install --python .venv/bin/python supertonic==1.3.1"
    return 1
  fi
  "${SUPERTONIC_DIR}/.venv/bin/python" -X utf8 -u "${SUPERTONIC_DIR}/server.py" \
    --host "${TTS_HOST}" --port "${TTS_PORT}" ${SUPERTONIC_ARGS}
}

serve_align() {
  if [ ! -x "${ALIGN_DIR}/venv/bin/python" ] || [ ! -d "${ALIGN_DIR}/${ALIGN_MODEL}" ]; then
    echo "${ALIGN_DIR}/venv/bin/python or ${ALIGN_DIR}/${ALIGN_MODEL} not found. copy the VocaLRC sidecar there first."
    return 1
  fi
  if ss -lnt 2>/dev/null | awk '{print $4}' | grep -q ":${ALIGN_PORT}\$"; then
    echo "port ${ALIGN_PORT} is already in use. the vocalrc sidecar may already be running."
    return 1
  fi
  preload_llm
  cd "${ALIGN_DIR}" || return 1
  PYTHONPATH=. venv/bin/python -X utf8 -u scripts/sidecar.py --model "${ALIGN_MODEL}" --device "${ALIGN_DEVICE}" \
    --host "${ALIGN_HOST}" --port "${ALIGN_PORT}" ${ALIGN_ARGS}
}

left_pane_command() {
  local btop_bin=""
  if [ "${OLLAMA_TMUX_BTOP:-1}" != "0" ]; then
    if [ -x "${HOME}/.local/bin/btop" ]; then
      btop_bin="${HOME}/.local/bin/btop"
    elif command -v btop >/dev/null 2>&1; then
      btop_bin="$(command -v btop)"
    fi
  fi
  if [ -n "${btop_bin}" ]; then
    printf "'%s'; exec bash" "${btop_bin}"
  else
    printf "exec bash"
  fi
}

env_args() {
  local name
  ENV_ARGS=()
  for name in "$@"; do
    [ -n "${!name}" ] && ENV_ARGS+=(-e "${name}=${!name}")
  done
}

is_running() {
  tmux has-session -t "=${SESSION}" 2>/dev/null
}

start_session() {
  if is_running; then
    echo "${SESSION} is already running."
    return 0
  fi
  tmux new-session -d -s "${SESSION}" -c "${HOME}" "$(left_pane_command)"
  env_args "${OLLAMA_ENV[@]}"
  tmux split-window -d -h -t "=${SESSION}:" -c "${HOME}" "${ENV_ARGS[@]}" "bash '${SCRIPT}' serve"
  if [ "${WHISPER_ENABLED}" != "0" ]; then
    env_args "${WHISPER_ENV[@]}" "${PRELOAD_ENV[@]}"
    tmux split-window -d -v -t "=${SESSION}:.1" -c "${HOME}" "${ENV_ARGS[@]}" "bash '${SCRIPT}' serve-whisper"
  fi
  if [ "${TTS_ENABLED}" != "0" ]; then
    env_args "${TTS_ENV[@]}" "${PRELOAD_ENV[@]}"
    tmux split-window -d -v -t "=${SESSION}:.1" -c "${HOME}" "${ENV_ARGS[@]}" "bash '${SCRIPT}' serve-tts"
  fi
  if [ "${TTS_CLONE_ENABLED}" != "0" ]; then
    env_args "${TTS_ENV[@]}" "${PRELOAD_ENV[@]}"
    tmux split-window -d -v -t "=${SESSION}:.1" -c "${HOME}" "${ENV_ARGS[@]}" "bash '${SCRIPT}' serve-tts-clone"
  fi
  if [ "${ALIGN_ENABLED}" != "0" ]; then
    env_args "${ALIGN_ENV[@]}" "${PRELOAD_ENV[@]}"
    tmux split-window -d -v -t "=${SESSION}:.1" -c "${HOME}" "${ENV_ARGS[@]}" "bash '${SCRIPT}' serve-align" 2>/dev/null \
      || tmux new-window -d -t "=${SESSION}:" -n align -c "${HOME}" "${ENV_ARGS[@]}" "bash '${SCRIPT}' serve-align"
  fi
  echo "${SESSION} started."
}

stop_session() {
  if tmux kill-session -t "=${SESSION}" 2>/dev/null; then
    echo "${SESSION} stopped."
  else
    echo "${SESSION} is not running."
  fi
  kill_leftovers
}

kill_leftovers() {
  local port
  pkill -f 'ollama runner' 2>/dev/null
  pkill -f '/lib/ollama/llama-server' 2>/dev/null
  for port in "${PORTS[@]}"; do
    fuser -k -TERM "${port}/tcp" >/dev/null 2>&1
  done
}

port_of() {
  local port="${1##*:}"
  case "${port}" in
    '' | *[!0-9]*) echo "$2" ;;
    *) echo "${port}" ;;
  esac
}

PORTS=("$(port_of "${OLLAMA_HOST}" 11434)")
[ "${WHISPER_ENABLED}" != "0" ] && PORTS+=("$(port_of "${WHISPER_PORT}" 8178)")
[ "${TTS_ENABLED}" != "0" ] && PORTS+=("$(port_of "${TTS_PORT}" 8179)")
[ "${TTS_CLONE_ENABLED}" != "0" ] && PORTS+=("$(port_of "${TTS_CLONE_PORT}" 8180)")
[ "${ALIGN_ENABLED}" != "0" ] && PORTS+=("$(port_of "${ALIGN_PORT}" 8788)")

ports_free() {
  local port
  for port in "${PORTS[@]}"; do
    ss -lnt 2>/dev/null | awk '{print $4}' | grep -q ":${port}\$" && return 1
  done
  return 0
}

wait_for_exit() {
  for _ in $(seq 1 30); do
    ports_free && return 0
    sleep 1
  done
  echo "ports ${PORTS[*]} are still in use after 30s. check: ss -lntp | grep -E ':($(IFS='|'; echo "${PORTS[*]}"))'"
  return 1
}

attach_if_terminal() {
  if [ -t 0 ] && [ -z "${TMUX}" ]; then
    exec tmux attach -t "=${SESSION}"
  fi
}

case "${1:-start}" in
  start)
    start_session
    attach_if_terminal
    ;;
  stop)
    stop_session
    ;;
  restart)
    stop_session
    wait_for_exit || exit 1
    start_session
    attach_if_terminal
    ;;
  view)
    if ! is_running; then
      echo "${SESSION} is not running. start it: $0 start"
      exit 1
    fi
    if [ -n "${TMUX}" ]; then
      echo "already inside tmux. detach first (Ctrl+b then d), then run: $0 view"
      exit 1
    fi
    exec tmux attach -r -t "=${SESSION}"
    ;;
  serve)
    serve
    echo "ollama exited. press enter to close this pane."
    read -r
    ;;
  serve-whisper)
    serve_whisper
    echo "whisper.cpp exited. press enter to close this pane."
    read -r
    ;;
  serve-tts)
    case "${TTS_ENGINE}" in
      supertonic) serve_supertonic ;;
      qwen) serve_tts "${TTS_MODEL}" "${TTS_PORT}" ;;
      *) echo "TTS_ENGINE must be qwen or supertonic, not ${TTS_ENGINE}." ;;
    esac
    echo "tts-server exited. press enter to close this pane."
    read -r
    ;;
  serve-tts-clone)
    serve_tts "${TTS_CLONE_MODEL}" "${TTS_CLONE_PORT}"
    echo "tts-server (clone) exited. press enter to close this pane."
    read -r
    ;;
  serve-align)
    serve_align
    echo "vocalrc sidecar exited. press enter to close this pane."
    read -r
    ;;
  *)
    echo "usage: $0 [start|stop|restart|view]"
    exit 1
    ;;
esac
