#!/usr/bin/env python3
"""生成一段合成测试录音（WAV），用来验证整条检测管线。

合成内容：
  · 底噪      —— -50 dBFS 白噪
  · 呼吸      —— 200~800 Hz 带限噪声，每次 1.2 秒，每 4 秒一次
  · 鼾声      —— 110 Hz 谐波栈，每次 1.2 秒

刻意让呼吸和鼾声在时间上错开，这样两者的检测数量都可以被精确断言。

用法：
    python3 tools/make_test_wav.py out.wav            # 默认 64 秒
    python3 tools/make_test_wav.py out.wav --seconds 120
"""

import argparse
import math
import random
import struct
import wave

SAMPLE_RATE = 12800


def band_limited_noise(rng, n, f_lo, f_hi, n_tones=60):
    """用一堆随机相位的正弦叠加近似带限噪声（比逐样本滤波简单且够用）。"""
    out = [0.0] * n
    for _ in range(n_tones):
        f = rng.uniform(f_lo, f_hi)
        phase = rng.uniform(0, 2 * math.pi)
        step = 2 * math.pi * f / SAMPLE_RATE
        acc = 0.0
        for i in range(n):
            out[i] += math.sin(acc)
            acc += step
    scale = 1.0 / math.sqrt(n_tones)
    return [v * scale for v in out]


def harmonic_stack(n, f0=110.0, n_harm=12):
    """110 Hz 的谐波栈，幅度按 1/h 衰减——接近软腭颤振的谱形。"""
    out = [0.0] * n
    for h in range(1, n_harm + 1):
        f = f0 * h
        if f >= SAMPLE_RATE / 2:
            break
        amp = 1.0 / h
        step = 2 * math.pi * f / SAMPLE_RATE
        acc = 0.0
        for i in range(n):
            out[i] += amp * math.sin(acc)
            acc += step
    peak = max(abs(v) for v in out) or 1.0
    return [v / peak for v in out]


def raised_cosine_env(n, rise=0.25):
    """升余弦包络：前 rise 比例淡入，其余保持。"""
    env = [1.0] * n
    r = max(1, int(n * rise))
    for i in range(r):
        env[i] = 0.5 * (1 - math.cos(math.pi * i / r))
    return env


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--seconds", type=int, default=64)
    ap.add_argument("--seed", type=int, default=7)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    total = args.seconds * SAMPLE_RATE
    sig = [rng.gauss(0.0, 1.0) * 0.00316 for _ in range(total)]  # -50 dBFS

    # ---- 呼吸 ----
    breath_len = int(1.2 * SAMPLE_RATE)
    for start_s in range(2, args.seconds, 4):
        start = start_s * SAMPLE_RATE
        if start + breath_len > total:
            break
        noise = band_limited_noise(rng, breath_len, 200.0, 800.0)
        env = raised_cosine_env(breath_len, rise=0.35)
        for i in range(breath_len):
            sig[start + i] += 0.05 * env[i] * noise[i]

    # ---- 鼾声 ----
    snore_len = int(1.2 * SAMPLE_RATE)
    for start_s in (4, 16, 28, 40, 52, 64, 76, 88):
        start = start_s * SAMPLE_RATE
        if start + snore_len > total:
            break
        tone = harmonic_stack(snore_len)
        env = raised_cosine_env(snore_len, rise=0.15)
        for i in range(snore_len):
            sig[start + i] += 0.25 * env[i] * tone[i]

    peak = max(abs(v) for v in sig) or 1.0
    if peak > 0.95:
        sig = [v * 0.95 / peak for v in sig]

    frames = bytearray()
    for v in sig:
        frames += struct.pack("<h", max(-32768, min(32767, int(v * 32767))))

    with wave.open(args.out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SAMPLE_RATE)
        w.writeframes(bytes(frames))

    print("已生成 %s（%d 秒，%d Hz，单声道 16 bit）" % (args.out, args.seconds, SAMPLE_RATE))


if __name__ == "__main__":
    main()
