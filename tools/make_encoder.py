"""Packs the sentence encoder that Skye uses to work out what an unfamiliar phrase means.

Input: the folder of sentence-transformers/all-MiniLM-L6-v2 (Apache License 2.0) with vocab.txt and model.safetensors.
Output: src/main/resources/ask/encoder.bin, read by AskMeaning.java.

    pip install numpy safetensors wordfreq
    python tools/make_encoder.py path/to/all-MiniLM-L6-v2 src/main/resources/ask/encoder.bin

Two things make it small: tokens that English small talk and rocketry don't need are left out (30522 -> about 17000),
and weights are rounded, to 4 bits for the word table and 8 bits for the layers. Run AskMeaning's main afterwards.
"""
import struct
import sys

import numpy as np
from safetensors.numpy import load_file
from wordfreq import zipf_frequency

src, out = sys.argv[1:3]
w = {k: v for k, v in load_file(src + "/model.safetensors").items()}
vocab = [l.rstrip("\n") for l in open(src + "/vocab.txt", encoding="utf8")]


def wanted(t):
    if not t.isascii() or t.startswith("[unused"):
        return False
    body = t[2:] if t.startswith("##") else t
    if t in ("[CLS]", "[SEP]", "[UNK]") or len(body) <= 2:
        return True
    if t.startswith("##"):
        return len(body) <= 5
    return body.isalpha() and zipf_frequency(body, "en") >= 3.6


keep = [i for i, t in enumerate(vocab) if wanted(t)]
D, LAYERS, HEADS, LONGEST = 384, 6, 12, 64
with open(out, "wb") as f:
    def floats(a):
        f.write(np.asarray(a, "<f4").tobytes())

    def rounded(m):  # one scale a row, then the row's weights as signed bytes
        top = np.abs(m).max(1) / 127
        top[top == 0] = 1
        floats(top)
        f.write(np.clip(np.round(m / top[:, None]), -127, 127).astype(np.int8).tobytes())

    f.write(struct.pack("<6i", 0x53454E31, len(keep), D, LAYERS, HEADS, LONGEST))
    text = "\n".join(vocab[i] for i in keep).encode()
    f.write(struct.pack("<i", len(text)) + text)
    e = w["embeddings.word_embeddings.weight"][keep].astype(np.float32).reshape(-1, 16)
    top = np.abs(e).max(1) / 7
    top[top == 0] = 1
    q = (np.clip(np.round(e / top[:, None]), -7, 7) + 8).astype(np.uint8).reshape(-1)
    floats(top)
    f.write((q[0::2] | q[1::2] << 4).tobytes())
    floats(w["embeddings.position_embeddings.weight"][:LONGEST] + w["embeddings.token_type_embeddings.weight"][0])
    floats(w["embeddings.LayerNorm.weight"])
    floats(w["embeddings.LayerNorm.bias"])
    for l in range(LAYERS):
        for name in ("attention.self.query", "attention.self.key", "attention.self.value", "attention.output.dense",
                     "attention.output.LayerNorm", "intermediate.dense", "output.dense", "output.LayerNorm"):
            m = w[f"encoder.layer.{l}.{name}.weight"]
            floats(m) if m.ndim == 1 else rounded(m)
            floats(w[f"encoder.layer.{l}.{name}.bias"])
print(len(keep), "tokens")
