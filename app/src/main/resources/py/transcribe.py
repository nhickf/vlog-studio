"""Word-timed transcript for Short captions: python transcribe.py <audio.wav> <out.json> [language]
Uses faster-whisper (small, int8, CPU). Prints progress lines "progress <0..1>"."""
import json, sys
from faster_whisper import WhisperModel

audio, out = sys.argv[1], sys.argv[2]
lang = sys.argv[3] if len(sys.argv) > 3 and sys.argv[3] != "auto" else None
model = WhisperModel("small", device="cpu", compute_type="int8")
segments, info = model.transcribe(audio, language=lang, word_timestamps=True, vad_filter=True)
words = []
for seg in segments:
    for w in seg.words or []:
        words.append({"w": w.word.strip(), "start": round(w.start, 3), "end": round(w.end, 3), "p": round(w.probability, 3)})
    print(f"progress {min(1.0, seg.end / max(info.duration, 0.1)):.3f}", flush=True)
json.dump({"language": info.language, "duration": info.duration, "words": words}, open(out, "w", encoding="utf-8"), ensure_ascii=False)
print(f"words {len(words)} language {info.language}", flush=True)
