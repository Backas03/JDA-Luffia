# JDA-Luffia
JDA로 제작된 강력한 노래 기능을 제공하는 디스코드 음악 봇 Luffia입니다. 여러 음성채팅방 동시 재생, 실시간 가사와 한국어 번역, AI 대기열 관리 등을 지원하며 
실시간 가사 표시, 일본어 가사발음, 한국어 가사번역, AI 타임스탬프 가사 보정, AI 가사 생성 등 다양하고 강력한 AI 기능들을 제공합니다.  <br>
<br>
플레이리스트를 포함하여 Spotify와 Youtube 검색이 가능하며 끊김없이 재생할 수 있는 AI 자동추천 기능과 비슷한곡끼리 이어주는 AI 셔플, 이퀄라이저, 볼륨조절, 간주점프, 다음줄 가사로 이동, 10초 전후 이동 등 다양한 노래기능을 제공합니다.  

https://github.com/user-attachments/assets/0649f49e-61ea-4c1e-ae01-06f09d5f702e

## 설치
### 1. config.yaml 작성
실행 폴더의 ``config.yaml`` 에 설정을 적습니다. 없으면 첫 실행 때 기본값으로 만들어 주고, 적지 않은 키는 [기본값](src/main/resources/config.yaml)을 씁니다. 다른 경로는 ``-Dluffia.config=<경로>`` 로 지정합니다. 토큰이 들어가니 커밋하지 마세요.

```yaml
discord:
  token: "<봇 토큰>"
  music-bot-tokens: []
  service-guilds: []
sources:
  spotify:
    client-id: ""
    client-secret: ""
    refresh-token: ""
llm:
  endpoints:
    - url: http://127.0.0.1:8765
asr:
  endpoints: []
```

| 키 | 설명 |
|---|---|
| ``discord.token`` | 봇 토큰 (필수) |
| ``bot.dev``, ``discord.dev-token`` | ``bot.dev: true`` 면 개발용 토큰으로 로그인 |
| ``discord.music-bot-tokens`` | 추가 노래봇 토큰 |
| ``discord.service-guilds`` | 명령어를 받을 서버 id. 비우면 모든 서버 |
| ``sources.spotify.*`` | 스포티파이 지원. 비우면 스포티파이만 꺼짐 (앱 소유자 Premium 필요) |
| ``music-player.opus-bitrate-kbps`` | 볼륨·이퀄라이저 때문에 다시 인코딩할 때의 Opus 비트레이트 (기본 256). ``0`` 이면 lavaplayer 기본값(약 99kbps) |
| ``music-player.motion-banner.*`` | 곡 카드 배너를 움짤로 교체 (Spotify Canvas, 없으면 유튜브에서 가장 많이 다시 본 장면). ffmpeg 필요, 경로는 ``ffmpeg``, 형식은 ``format`` (``webp``·``gif``), 유튜브 장면 수는 ``scenes`` |
| ``llm.*`` | 가사 번역·AI 서버. 아래 "가사 번역" |
| ``asr.endpoints`` | 가사 싱크 보정·AI 가사 변환·AI 가사 전사. 아래 "ASR 서버" |
| ``tts.*`` | 채팅 읽어 주기. 아래 "TTS" |
| ``web.*`` | 공식 사이트와 웹 조작판. ``enabled: true`` 로 켜고 ``public-url`` 에 밖에서 여는 주소(``https://...``)를 적으면 조작판에 웹 조작판 버튼이 생김. 봇은 기본으로 ``127.0.0.1:8090`` 에서만 받으니 HTTPS 역방향 프록시로 연결 |

모든 키는 ``LUFFIA_<경로>`` 환경 변수로 덮어쓸 수 있습니다 (예: ``LUFFIA_DISCORD_TOKEN``, 목록은 쉼표 구분). ``llm.endpoints``, ``asr.endpoints`` 는 파일에만 적을 수 있습니다.

### 2. 실행
- JDK 25 이상이 필요합니다 (디스코드 음성 암호화 라이브러리 JDAVE 요구사항).
- 개발: ``./gradlew run``
- 배포: ``./gradlew fatJar`` 로 ``build/libs/JDA-Luffia-1.0.0-SNAPSHOT-all.jar`` 를 만들고, ``config.yaml`` 이 있는 폴더에서 ``java -Dfile.encoding=UTF-8 -jar JDA-Luffia-1.0.0-SNAPSHOT-all.jar``

## 데모 영상
해당 데모영상들은 NVIDIA GeForce RTX 5080, AMD Radeon RX 7800 XT를 사용하였습니다. 여러대의 GPU 서버를 추가 또는 상위 모델의 GPU를 사용하여 퍼포먼스를 향상시킬 수 있습니다.

### 1. 전체 데모
https://github.com/user-attachments/assets/c91fb240-f77f-4411-abfc-5ee6b4db37b0

### 2. AI 타임스탬프 가사
시간 정보가 없는 가사에 AI 로 싱크를 맞춰 띄웁니다.

https://github.com/user-attachments/assets/2b79e159-eeee-4df3-bb4d-33d478a753ae

### 3. AI 생성 가사
가사를 못 찾은 곡은 AI 가 받아 적어 띄웁니다.

https://github.com/user-attachments/assets/5044eec6-d06f-44ba-ac81-fcc2b707bc14

### 4. 기존 데모
6코어 CPU 로 LLM 번역을 돌린 영상입니다. GPU 를 쓰면 더 빠릅니다.

https://github.com/user-attachments/assets/7bd6bd92-021b-4578-8bd5-e2e310b9ec6b

https://github.com/user-attachments/assets/5cb94339-9e2c-490b-86a9-42d63d0af4d4

## 명령어
| 명령어 | 설명 |
|---|---|
| ``/재생 <검색어·링크> (출처)`` | 유튜브·스포티파이 곡/앨범/플레이리스트 재생 |
| ``/대기열`` | 현재 곡, 대기열, 다음 추천 보기 |
| ``/스킵 (곡수)`` | 건너뛰기 |
| ``/일시정지`` | 일시정지 / 다시 재생 |
| ``/셔플`` | 대기열 무작위 섞기 |
| ``/ai셔플`` | 비슷한 곡끼리 이어지게 섞기 |
| ``/ai맞춤재생`` | 내 청취 기록에 어울리는 곡 한 곡을 골라 재생 |
| ``/반복모드 <모드>`` | 현재 곡 / 전체 / 반복 없음 |
| ``/볼륨 (0~200)`` | 볼륨 변경 (기본 10) |
| ``/속도 <0.2~3.0>`` | 재생 속도 변경 |
| ``/이퀄라이저 <모드>`` | 저음 강조, 보컬 강조 등 |
| ``/노래방모드 (모드)`` | 에코 / 보컬 제거 / 끄기 |
| ``/가사 (모드) (오프셋)`` | 실시간·전체 가사 표시, 싱크 조정(ms) |
| ``/가사발음`` | 실시간 일본어 가사 아래 한국어 발음 켜기·끄기 |
| ``/청취기록 (동작)`` | 내 청취 기록 수집 켜기·끄기, 기록 삭제 |
| ``/청취요약 (기간)`` | 내 청취 기록을 AI 요약 카드로 보기 (요약·패턴·기록·서버 랭킹) |
| ``/tts-채널지정`` | 이 채널의 메시지를 작성자가 있는 음성채널에서 읽어 주기 (다시 쓰면 해제, 채널 관리 권한) |
| ``/tts-목소리학습동의`` | 음성채널에서 내 목소리를 학습하도록 동의 (다시 쓰면 철회하고 학습한 목소리 삭제) |
| ``/tts-목소리변경 <내목소리·기본>`` | 내 메시지를 내 목소리 또는 기본 목소리로 읽기 |
| ``/ai관리 <켜기·끄기·상태·디버그·테스트모드 가사생성>`` | AI 기능 관리, 원본 가사와 AI 생성 가사 비교(CER) (제작자 전용) |
| ``/나가기`` | 대기열 초기화 후 퇴장 |
| ``/도움말`` | 도움말 |

**조작판**: 곡 카드 오른쪽 아래 ``조작`` 을 누르면 누른 사람에게만 재생·구간 이동(간주 점프, 가사 줄 이동)·소리·가사·대기열 조작판이 뜹니다.

**가사**: 곡이 시작되면 곡 카드에 실시간 가사(LRCLIB)를 띄우고, 번역 서버가 있으면 한국어 번역을 줄마다 붙입니다. 유튜브 제목으로 가사를 못 찾으면 AI 로 곡명을 추정해 다시 찾습니다.

**AI 추천**: 조작판의 ``AI 추천`` 을 켜면 대기열이 빌 때 비슷한 곡을 골라 이어서 틀어 줍니다. ``/ai셔플``·``/ai맞춤재생`` 은 사용자별 20초에 1번, 서버별 시간당 60번까지 쓸 수 있습니다.

## 설정 가이드
### 여러 음성채팅방 동시 재생
봇 하나가 서버마다 음성채팅방 하나를 맡습니다. 더 필요하면 봇 계정을 만들어 ``discord.music-bot-tokens`` 에 넣고 서버에 초대합니다.

![image](https://github.com/Backas03/JDA-Luffia/assets/71801733/8850d664-b12c-4569-b403-59e358bb796c)
![image](https://github.com/Backas03/JDA-Luffia/assets/71801733/95db993f-c22c-4c16-86cd-f8f3a28da4b5)

### 스포티파이 플레이리스트
1. Spotify 개발자 대시보드의 앱 Redirect URI 에 ``http://127.0.0.1:8888/callback`` 추가
2. ``sources.spotify.client-id`` / ``client-secret`` 을 채우고 ``./gradlew spotifyLogin`` 실행 후 로그인
3. 출력된 refresh token 을 ``sources.spotify.refresh-token`` 에 넣고 재시작

로그인한 계정이 만들었거나 저장한 플레이리스트만 재생됩니다. 아티스트 링크는 지원하지 않습니다.

### 가사 번역
아래 중 하나를 띄우고 주소를 ``llm.endpoints`` 에 넣은 뒤 재시작합니다. 같은 서버를 AI 셔플과 AI 추천도 씁니다.

| 방식 | 실행 | 주소 |
|---|---|---|
| llama.cpp + Tri-7B (CPU, 권장) | ``translator/llm/setup.sh`` → ``translator/llm/run.sh`` | ``http://127.0.0.1:8765`` |
| NLLB (가볍지만 품질 낮음) | ``translator/setup.sh`` → ``translator/run.sh`` | ``http://127.0.0.1:8765`` |
| Ollama (GPU, 가장 빠름) | ``ollama pull gemma4:12b`` | ``http://127.0.0.1:11434`` |

- llama.cpp 는 RAM 약 6GB 를 씁니다. 포트는 ``TRANSLATOR_PORT``, 스레드는 ``LLM_THREADS`` 로 바꿉니다. Windows GPU PC 는 llama.cpp CUDA 릴리스를 ``translator/llm/bin`` 에 풀고 ``run-gpu.bat`` 로 실행합니다.
- Ollama 는 ``OLLAMA_CONTEXT_LENGTH=8192``, ``OLLAMA_KEEP_ALIVE=-1`` 을 권장합니다. 다른 PC 에서 접속하면 ``OLLAMA_HOST=0.0.0.0`` 도 설정합니다. Linux 에서는 ``translator/ollama/run.sh`` 를 ``~/ai-server.sh`` 로 복사해 ``~/ai-server.sh start`` 로 tmux 세션 ``ai-server`` 에 띄웁니다 (``start|stop|restart|view``). 같은 세션에 whisper.cpp 서버도 ``8178`` 포트로 함께 올립니다. ``WHISPER_CPP_DIR`` (기본 ``~/whisper.cpp``) 의 ``build/bin/whisper-server`` 와 ``models/ggml-large-v3-turbo-q8_0.bin`` 을 쓰며, 없으면 해당 pane 에 Vulkan 빌드·모델 받는 명령을 찍어 줍니다. ``WHISPER_ENABLED=0`` 으로 끕니다. 서버별 값은 ``~/.config/ai-server.env`` 에 ``export WHISPER_MODEL=$HOME/whisper.cpp/models/ggml-large-v3-turbo.bin`` 처럼 적어 두면 런처가 읽습니다 (추가 인자는 ``WHISPER_ARGS``, 기본 ``-fa``).
- 한 GPU 에 LLM 과 ASR 을 같이 올리므로 런처는 ``OLLAMA_FLASH_ATTENTION=1``, ``OLLAMA_KV_CACHE_TYPE=q8_0`` 으로 KV 캐시를 절반으로 줄입니다 (끄려면 ``~/.config/ai-server.env`` 에 ``export OLLAMA_FLASH_ATTENTION=0``, ``export OLLAMA_KV_CACHE_TYPE=f16``). Ollama 가 띄우는 llama-server 의 프롬프트 캐시도 ``LLAMA_ARG_CACHE_RAM=2048`` (MiB) 로 제한합니다. 기본값 8192 MiB 를 그대로 두면 요청마다 KV 상태를 RAM 에 쌓아 8GB 까지 차지합니다 (``0`` 이면 끔). whisper pane 은 ``OLLAMA_PRELOAD_MODEL`` (기본 ``gemma4:12b``) 을 먼저 불러온 뒤 whisper-server 를 띄워, ASR 이 VRAM 을 먼저 차지해 LLM 레이어가 CPU 로 밀리는 일을 막습니다. 모델이 ``100% GPU`` 가 아니면 pane 에 경고를 찍습니다. 봇이 쓰는 모델명으로 맞추고, ``0`` 이면 미리 불러오지 않습니다.
- 모델은 ``llm.model-override`` 로 고정합니다 (서버별 ``model`` 이 우선).

### 여러 GPU 서버
```yaml
llm:
  endpoints:
    - url: http://gpu-pc-1:11434
      label: RTX 5080
      model: luffia
      slots: 4
    - url: http://gpu-pc-2:11434
      label: RX 7800 XT
  fallback:
    url: http://127.0.0.1:8765
    label: CPU
    start-command: /home/<사용자>/JDA-Luffia/translator/llm/run.sh
    stop-command: pkill -f llama-server
```
- ``slots``: 서버에 동시에 넣을 요청 수 (1~8, 기본 1). Ollama 의 ``OLLAMA_NUM_PARALLEL`` 과 맞춥니다. 서버가 그보다 적게 처리하면 봇이 시작할 때 재서 그만큼만 씁니다.
- 요청은 측정한 속도를 보고 가장 빨리 끝날 GPU 로 보냅니다. 현재 곡 번역과 AI 셔플이 미리 번역보다 우선합니다.
- ``fallback``: GPU 가 모두 꺼졌을 때만 쓰는 CPU 서버입니다. 비우면 ``endpoints`` 가 2개 이상일 때 마지막 항목이 대신합니다. ``start-command`` / ``stop-command`` 를 적으면 봇이 GPU 상태에 따라 CPU 서버를 켜고 끕니다 (Linux 전용).
- 서버 상태와 속도는 ``/ai관리 상태`` 로 확인합니다.
- ``luffia`` 모델은 아래 ``Modelfile`` 로 ``ollama create luffia -f Modelfile`` 을 실행해 만듭니다.
```
FROM gemma4:12b
PARAMETER num_ctx 8192
```

### 번역 모델 비교
같은 가사와 곡 목록을 여러 모델에 보내 번역과 태깅 결과를 나란히 비교합니다. 봇의 ``TranslationClient`` / ``AiTrackTagger`` 를 그대로 써서 프롬프트, 스키마, 재시도, 수용 검사가 운영과 같습니다.
```bash
./gradlew llmCompare --args="--songs tools/llm_compare_songs.example.txt --model gemma12=http://gpu-pc-2:11434|gemma4:12b --model e4b=http://gpu-pc-2:11434|gemma4:e4b"
```
- 보고서는 ``build/llm-compare/report-<시각>.md`` 에 남습니다 (``--out`` 으로 변경). 요약, 곡별 번역 표, 태깅 표, 건너뛴 곡이 들어갑니다.
- 요약의 ``1차 거절 줄`` 은 첫 답이 봇의 수용 검사에 걸린 줄 수로, 작은 모델로 바꿀지 볼 때 가장 중요한 지표입니다. ``최종 실패 줄`` 은 재시도까지 모두 거절된 줄이고 표에 ``⚠ 번역 실패: <마지막 답>`` 으로 나옵니다. 재시도로 고쳐진 줄은 ``↻`` 로 표시합니다.
- 모델은 한 번에 하나씩 돌리고, 시간은 모델 로딩을 뺀 값입니다. 가사가 있는 앞의 ``--max-translate`` 곡 (기본 8) 만 번역하고 태깅은 모든 곡에 합니다. 서버가 끊기면 백오프가 끝난 뒤 그 곡을 한 번 더 시도합니다.
- 가사는 LRCLIB 에서 찾습니다. ``--lyrics-dir`` 폴더에 ``<곡 줄 그대로>.txt`` 나 ``.lrc`` 를 두면 그 파일을 씁니다. 파일 이름에 못 쓰는 ``\ / : * ? " < > |`` 는 ``_`` 로 바꾼 이름 (예: ``AC_DC - Back In Black.txt``) 도 찾습니다. 캐시는 ``build/llm-compare/cache`` 를 써서 봇 캐시를 건드리지 않습니다.
- Tri-7B 는 CPU llama-server (``--model tri=http://127.0.0.1:8765|Tri-7B``) 로 품질만 비교할 수 있습니다 (속도는 비교 불가). CPU 에서는 태깅이 ``requestJson`` 의 120초 제한에 걸릴 수 있으니 곡 목록을 짧게 하거나 번역 결과만 봅니다. GPU 속도까지 보려면 GGUF 를 Ollama 로 가져온 뒤 그 모델명을 씁니다.
- ``OLLAMA_MAX_LOADED_MODELS=1`` 인 서버는 모델을 바꿀 때마다 봇이 쓰는 모델을 내립니다. 봇이 쉬고 있을 때 돌립니다. 비교한 Ollama 모델은 끝날 때마다 내리므로, 운영 중인 AI 서버에 돌렸다면 ``~/ai-server.sh restart`` 로 봇 모델을 먼저 다시 올립니다.

### ASR 서버
``asr.endpoints`` 에 서버(``url``, ``label``)를 적으면 가사 싱크 자동 보정, AI 가사 변환(타임스탬프 없는 가사에 시각 붙이기), 가사가 없을 때의 AI 전사가 켜집니다. 예전 키 ``whisper`` 와 ``LUFFIA_WHISPER_*`` 도 당분간 읽습니다. 서버는 OpenAI 호환 ``/v1/audio/transcriptions`` 로 단어별 타임스탬프(``words``)를 돌려줘야 합니다. 곡 언어를 모를 때는 ``language=auto`` 를 보냅니다. whisper.cpp 서버는 ``url`` 에 ``/inference`` 까지 적습니다 (예: ``http://gpu-pc-2:8178/inference``). 런처로 띄운 whisper.cpp 는 ``--inference-path /v1/audio/transcriptions`` 로 뜨므로 주소만 적습니다 (예: ``http://gpu-pc-2:8178``).

``asr.aligner.url`` 에 VocaLRC 정렬 서버 주소(예: ``http://<host>:8788``)를 적으면 싱크 보정과 AI 가사 변환의 시각을 정렬 서버로 맞추고(가사 줄을 함께 보내 줄 시작 시각을 받음), 실패하면 ``asr.endpoints`` 의 ASR 서버 결과를 씁니다. AI 서버 런처는 ``~/.config/ai-server.env`` 에 ``export ALIGN_ENABLED=1`` 을 적으면 ``~/vocalrc-align`` 의 정렬 서버를 ``8788`` 포트에 함께 띄웁니다.

### Qwen3-ASR 서버
``tools/qwen_asr_server.py`` 는 Qwen3-ASR + Qwen3-ForcedAligner 로 같은 ``/v1/audio/transcriptions`` 응답을 만드는 서버라 ``asr.endpoints`` 에 그대로 적으면 됩니다.
```
pip install torch --index-url https://download.pytorch.org/whl/cu128
pip install -r tools/qwen_asr_requirements.txt
QWEN_ASR_PORT=8001 python tools/qwen_asr_server.py
```
보컬 분리를 쓰려면 ``pip install "audio-separator[gpu]" audioread`` 를 추가로 설치하고, 이때 torch 가 CPU 빌드로 바뀌므로 첫 줄의 torch 설치를 다시 실행합니다 (torchvision 이 딸려 오면 ``pip uninstall torchvision``).
| 변수 | 기본값 | 설명 |
|---|---|---|
| ``QWEN_ASR_MODEL`` | ``Qwen/Qwen3-ASR-1.7B`` | ASR 모델 |
| ``QWEN_ASR_ALIGNER`` | ``Qwen/Qwen3-ForcedAligner-0.6B`` | 단어 타임스탬프용 정렬 모델 |
| ``QWEN_ASR_ALIGN`` | ``1`` | ``0`` 이면 정렬을 끄고 세그먼트 텍스트만 돌려줌 (평가용) |
| ``QWEN_ASR_BACKEND`` | ``transformers`` | ``vllm`` 은 Linux 에서만. ``llamacpp`` 는 인식을 llama-server(Qwen3-ASR GGUF)에 맡기고 정렬만 PyTorch 로 해 VRAM 을 아낌 |
| ``QWEN_ASR_LLAMA_URL`` | ``http://127.0.0.1:8081`` | ``llamacpp`` 백엔드가 쓰는 llama-server 주소 (2026-05 이후 빌드 b9173+ 필요) |
| ``QWEN_ASR_DEVICE`` / ``QWEN_ASR_ATTN`` | ``cuda`` / ``sdpa`` | Windows 에는 flash-attn 이 없으므로 ``sdpa`` 유지 |
| ``QWEN_ASR_SEPARATE`` | ``off`` | ``off``: 원음 그대로. ``input``: 보컬만 분리해 인식. ``vad``: 보컬 에너지로 노래 구간만 찾아 원음을 그 구간만 인식 (환각 억제) |
| ``QWEN_ASR_SEPARATOR_MODEL`` | ``htdemucs.yaml`` | 분리 모델. ``model_bs_roformer_ep_317_sdr_12.9755.ckpt`` 가 조금 더 정확하지만 2배 느림 |
| ``QWEN_ASR_SEPARATOR_OVERLAP`` / ``QWEN_ASR_SEPARATOR_BATCH`` | ``2`` / ``4`` | BS-RoFormer 겹침 횟수와 배치. 라이브러리 기본값 8/1 은 곡당 100초가 넘게 걸림 |
| ``QWEN_ASR_CHUNK_SECONDS`` | ``30`` | 조용한 지점에서 자르는 길이. ``0`` 이면 자르지 않음 |
| ``QWEN_ASR_VAD_THRESHOLD`` | ``0.1`` | ``vad`` 모드에서 노래로 볼 에너지 비율 |
| ``QWEN_ASR_HOST`` / ``QWEN_ASR_PORT`` | ``0.0.0.0`` / ``8000`` | 바인드 주소 |

``prompt`` 폼 필드를 보내면 인식 문맥으로 전달합니다. ``language`` 가 없으면 청크별 감지 결과의 다수 언어로 고정해 어긋난 청크를 다시 인식하지만, 힌트를 주는 쪽이 훨씬 정확합니다. 정렬 모델은 한국어·일본어·영어·중국어 등 11개 언어만 지원하므로 그 밖의 언어는 ``QWEN_ASR_ALIGN=0`` 으로 씁니다.

``tools/asr_eval.py`` 는 폴더의 곡(``.mp3`` 등)과 같은 이름의 ``.txt``/``.lrc`` 가사를 비교해 엔드포인트별 CER/WER 를 냅니다 (ffmpeg 필요, WER 은 일본어에 의미 없음). 곡 이름과 같은 ``.lang`` 파일에 ``ko`` 처럼 적으면 언어 힌트로 보냅니다.
```
python tools/asr_eval.py --dir songs --endpoint whisper=http://gpu-pc-1:8000 --endpoint qwen=http://gpu-pc-1:8001 --out results.json
```
언어 힌트 포함, 영어·한국어·일본어 1곡씩 잰 CER 과 곡당 소요 시간입니다 (마지막 행 외에는 RTX 5080, 표본이 작으니 참고만).

| 설정 | 영어 | 한국어 | 일본어 | 곡당 |
|---|---|---|---|---|
| ``SEPARATE=off`` | 3.4% | 12.5% | 8.7% | 3~6초 |
| ``SEPARATE=vad`` + htdemucs | 1.7% | 11.7% | 9.4% | 17~20초 |
| ``SEPARATE=vad`` + BS-RoFormer | 1.3% | 12.1% | 7.5% | 약 40초 |
| ``SEPARATE=input`` + htdemucs | 2.7% | 13.3% | 12.0% | 14~16초 |
| ``BACKEND=llamacpp`` Q8_0 (RX 7800 XT, Vulkan) | 3.0% | 7.7% | 7.2% | 6~9초 |

힌트 없이 일본어 곡을 넣으면 ``off`` 기준 12.4% 로 떨어지므로 Java 가 보내는 언어 힌트가 중요합니다.

### TTS
``/tts-채널지정`` 을 쓴 채널에 올라오는 메시지를 작성자가 들어가 있는 음성채널에서 읽어 줍니다. 노래가 나오는 중이면 노래 소리를 줄이고 함께 섞어 보냅니다. qwentts.cpp ``tts-server`` 처럼 OpenAI 호환 ``/v1/audio/speech`` (pcm) 를 주는 서버 주소를 적으면 켜집니다.
```yaml
tts:
  url: http://gpu-pc-2:8179
```
목소리·언어·음량은 ``tts.voice``, ``tts.language``, ``tts.gain``, ``tts.music-gain`` 으로 바꿉니다. AI 서버 런처(``~/ai-server.sh``)는 ``~/.config/ai-server.env`` 에 ``export TTS_ENABLED=1`` 을 적으면 ``~/qwentts.cpp`` 의 ``tts-server`` 를 Vulkan 으로 ``8179`` 포트에 함께 띄웁니다. 모델은 Q8_0 을 씁니다 (Q4_K_M 은 끝없이 생성함).

그래픽 메모리를 쓰지 않으려면 ``translator/tts`` 를 ``~/supertonic`` 에 복사하고 ``export TTS_ENGINE=supertonic`` 을 적습니다. CPU 로 읽으며 목소리는 ``SUPERTONIC_ARGS`` 의 ``--voice`` (F1~F5, M1~M5) 로 고릅니다. 이상하게 읽는 영어 이름은 ``names.json`` 에 한글로 적습니다.

``tts.clone-url`` 에 Base 모델을 띄운 두 번째 ``tts-server`` 주소를 적으면 내 목소리로 읽기가 켜집니다. ``/tts-목소리학습동의`` 를 쓴 사람의 목소리만 녹음해 ``tts.voices-dir`` (기본 ``data/tts-voices``) 에 보관합니다. 가장 좋은 10초 이내 조각 하나를 ``asr`` 서버로 받아쓴 글과 함께 복제 서버에 등록하고, 받아쓰기가 아직 없으면 소리만 등록했다가 글이 생기면 다시 등록합니다. 한 번 더 쓰면 학습을 멈추고 저장된 목소리와 받아쓴 글을 지웁니다.

### 로그
``logs/luffia.log`` (매일·크기별 분할, 14일 보관) 와 ``logs/luffia-error.log`` (WARN 이상) 에 기록합니다. ``config.yaml`` 의 ``logging.dir``, ``logging.level``, ``logging.console`` 로 위치·레벨·콘솔 출력을 바꿉니다.

### 캐시
번역, 가사, AI 태그, 서버 속도 등을 ``cache/`` 에 저장해 재시작 후에도 씁니다. 위치는 ``cache.dir`` 로 바꾸고, 폴더를 지우면 초기화됩니다.

### 청취 기록
맞춤 추천을 위해 신청·청취·스킵 기록을 ``data/listening.db`` (SQLite) 에 저장합니다. ``listening.enabled: false`` 로 끄고 ``listening.dir`` 로 위치를 바꿉니다. 사용자는 ``/청취기록`` 으로 수집을 끄거나 자기 기록을 삭제할 수 있습니다. ``/청취요약`` 카드는 ffmpeg 가 있으면 움직이는 WebP, 없으면 PNG 로 보내며, 글꼴은 jar 에 포함된 Pretendard JP (SIL OFL) 를 씁니다.

## 게임 전적 검색
- ``!메이플정보 <닉네임>`` (불안정)

## 개발
- 명령어 끄기: ``Luffia.java`` 에서 해당 ``registerSlashCommand`` / ``registerCommand`` 줄을 주석 처리합니다.
- prefix 변경: ``Luffia.java`` 의 ``new CommandManager("!", this)`` 에서 ``"!"`` 를 바꿉니다 (슬래시 명령어는 영향 없음).
- PR 코드는 시작과 끝을 ``/* [닉네임] add ... start */``, ``/* [닉네임] add ... end */`` 로 표기합니다.

## 라이선스
Apache-2.0 + 추가 조건. 봇을 운영하면 도움말 같은 정보 화면에 ``Luffia by Backas03`` 과 ``https://github.com/Backas03/JDA-Luffia`` 를 표시해야 합니다. 자세한 내용은 ``LICENSE`` 를 보세요.
