"""生成门铃播报音频：叮咚门铃音 + "有客人来了" 语音，输出 assets/doorbell.mp3。

输入：$env:TEMP\speech.mp3（edge-tts 合成的语音，仅含"有客人来了"）
输出：app/src/main/assets/doorbell.mp3
"""
import math
import os
import struct
import sys
import wave

import lameenc
import miniaudio
import numpy as np

SR = 44100
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "doorbell.mp3")
SPEECH = os.path.join(os.environ.get("TEMP", "."), "speech.mp3")


def bell(freq: float, dur: float, gain: float = 0.8) -> np.ndarray:
    n = int(SR * dur)
    t = np.arange(n) / SR
    env = np.exp(-6.0 * t)
    # 基频 + 两个泛音，听起来更像门铃金属音
    sig = (
        np.sin(2 * math.pi * freq * t)
        + 0.35 * np.sin(2 * math.pi * freq * 2 * t)
        + 0.18 * np.sin(2 * math.pi * freq * 3 * t)
    ) * env
    sig *= gain / max(1e-9, np.max(np.abs(sig)))
    return sig


def silence(dur: float) -> np.ndarray:
    return np.zeros(int(SR * dur))


def decode_mp3(path: str) -> np.ndarray:
    data = miniaudio.decode_file(
        path,
        output_format=miniaudio.SampleFormat.SIGNED16,
        nchannels=1,
        sample_rate=SR,
    )
    return np.array(data.samples, dtype=np.float32) / 32768.0


def main() -> int:
    if not os.path.exists(SPEECH):
        print("missing speech mp3: " + SPEECH, file=sys.stderr)
        return 1
    # 叮（880Hz）— 0.18s — 咚（660Hz），经典门铃节奏
    parts = [
        silence(0.06),
        bell(880.0, 0.50, 0.85),
        silence(0.16),
        bell(660.0, 0.62, 0.75),
        silence(0.22),
        decode_mp3(SPEECH),
        silence(0.10),
    ]
    audio = np.concatenate(parts)
    audio = np.clip(audio, -1.0, 1.0)
    pcm = (audio * 32767.0).astype("<i2").tobytes()

    enc = lameenc.Encoder()
    enc.set_bit_rate(128)
    enc.set_in_sample_rate(SR)
    enc.set_channels(1)
    enc.set_quality(2)
    data = enc.encode(pcm)
    data += enc.flush()

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as f:
        f.write(bytes(data))
    print("wrote %s  %.2fs  %d bytes" % (OUT, len(audio) / SR, len(data)))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
