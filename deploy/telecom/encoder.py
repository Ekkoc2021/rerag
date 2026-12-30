"""Small CPU encoder. Documents are never mixed in the same attention window."""
from pathlib import Path
import hashlib
import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer


def unit(rows):
    mean = np.mean(rows, axis=0)
    norm = np.linalg.norm(mean)
    if not np.isfinite(norm) or norm < 1e-8:
        raise ValueError("empty vector")
    return (mean / norm).tolist()


class Encoder:
    def __init__(self):
        artifacts = ["model/model.onnx", "model/tokenizer.json"]
        self.version = hashlib.sha256(b"".join(
            hashlib.file_digest(Path(path).open("rb"), "sha256").digest() for path in artifacts
        )).hexdigest()
        options = ort.SessionOptions()
        options.inter_op_num_threads = options.intra_op_num_threads = 1
        self.session = ort.InferenceSession(artifacts[0], options, providers=["CPUExecutionProvider"])
        self.tokenizer = Tokenizer.from_file(artifacts[1])
        self.tokenizer.no_truncation()

    def encode(self, sections):
        """Mean-pool each section using its offsets AFTER attention over the complete page."""
        text = "\n".join(sections)
        tokens = self.tokenizer.encode(text)
        if len(tokens.ids) > 512:
            raise ValueError("split long pages first")
        values = {"input_ids": tokens.ids, "attention_mask": tokens.attention_mask,
                  "token_type_ids": tokens.type_ids}
        states = self.session.run(None, {
            arg.name: np.array([values[arg.name]], dtype=np.int64) for arg in self.session.get_inputs()
        })[0][0]
        result, lo = [], 0
        for part in sections:
            hi = lo + len(part)
            rows = [state for state, (a, b) in zip(states, tokens.offsets, strict=True)
                    if lo <= a < b <= hi]
            if not rows:
                raise ValueError("no tokens in section")
            result.append(unit(rows))
            lo = hi + 1
        return result
