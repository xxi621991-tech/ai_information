# 本地句向量模型的加载与推理。
# 模型权重由单独脚本准备，聚类推理时在 CPU 运行。
"""Pinned, offline CPU sentence encoder. No network calls occur at inference."""
from __future__ import annotations
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import time

MODEL_ID = 'sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2'
MODEL_REVISION = 'e8f8c211226b894fcb81acc59f3b34ba3efd5f42'
MODEL_DIMENSION = 384
MAX_SEQUENCE_LENGTH = 128
MODEL_FILES = {
    'model.onnx': ('onnx/model_quint8_avx2.onnx', '98a01d88b7de996cdea58c32ca71208c09968d143798814b2ea09d3439dc334f', 150 * 1024 * 1024),
    'tokenizer.json': ('tokenizer.json', '2c3387be76557bd40970cec13153b3bbf80407865484b209e655e5e4729076b8', 12 * 1024 * 1024),
    'sentence_bert_config.json': ('sentence_bert_config.json', '70f4448f31320443fe3557cacea5abf2dcc4915dda8c80646bec9f3bb0aa5a1f', 4096),
    'pooling_config.json': ('1_Pooling/config.json', '4be450dde3b0273bb9787637cfbd28fe04a7ba6ab9d36ac48e92b11e350ffc23', 4096),
    'config.json': ('config.json', '6300193cb75e01cf80c96decef7187dfb33094d97cc1490b7ead6ff134476e4e', 4096),
}

def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


# 检查要求的文件与摘要校验值，加载缺失或不匹配的模型会提前报错。
def validate_model(directory: Path) -> None:
    for filename, (_, expected, limit) in MODEL_FILES.items():
        path = directory / filename
        if not path.is_file():
            raise ValueError('语义模型未安装，请先运行 semantic_download.py 显式下载固定版本模型')
        if path.stat().st_size > limit or file_sha256(path) != expected:
            raise ValueError('语义模型文件校验失败，请重新运行 semantic_download.py')
    manifest = json.loads((directory / 'manifest.json').read_text(encoding='utf-8'))
    if manifest.get('id') != MODEL_ID or manifest.get('revision') != MODEL_REVISION:
        raise ValueError('语义模型元数据版本不匹配')


class SentenceEncoder:
    def __init__(self, directory: Path):
        import numpy as np
        import onnxruntime as ort
        from tokenizers import Tokenizer
        validate_model(directory)
        self.np = np
        self.tokenizer = Tokenizer.from_file(str(directory / 'tokenizer.json'))
        pad_id = self.tokenizer.token_to_id('<pad>')
        if pad_id is None:
            raise ValueError('模型 tokenizer 缺少 pad token')
        self.tokenizer.enable_truncation(max_length=MAX_SEQUENCE_LENGTH)
        self.tokenizer.enable_padding(pad_id=pad_id, pad_token='<pad>')
        options = ort.SessionOptions()
        options.intra_op_num_threads = min(4, os.cpu_count() or 1)
        options.inter_op_num_threads = 1
        self.session = ort.InferenceSession(str(directory / 'model.onnx'), options, providers=['CPUExecutionProvider'])
        self.inputs = {item.name for item in self.session.get_inputs()}
        self.cache = sqlite3.connect(str(directory / 'embeddings.sqlite'), timeout=10)
        self.cache.execute('CREATE TABLE IF NOT EXISTS embeddings (key TEXT PRIMARY KEY, vector BLOB NOT NULL, used REAL NOT NULL)')
        self.cache_hits = 0
        self.inferred_count = 0

    # 把标题和摘要拆成模型输入，合并有效字词的表示，再将每条向量归一化，便于计算相似度。
    def encode(self, texts: list[str]):
        np = self.np
        vectors = [None] * len(texts)
        missing = []
        for index, text in enumerate(texts):
            key = hashlib.sha256((MODEL_REVISION + '\nsemantic-input-v1\n' + text).encode('utf-8')).hexdigest()
            row = self.cache.execute('SELECT vector FROM embeddings WHERE key=?', (key,)).fetchone()
            if row:
                cached = np.frombuffer(row[0], dtype=np.float32)
                if cached.shape == (MODEL_DIMENSION,) and np.isfinite(cached).all() and abs(float(np.linalg.norm(cached)) - 1) < 0.001:
                    vectors[index] = cached.copy()
                    self.cache.execute('UPDATE embeddings SET used=? WHERE key=?', (time.time(), key))
                    self.cache_hits += 1
                    continue
            missing.append((index, text, key))
        for offset in range(0, len(missing), 16):
            batch = missing[offset:offset + 16]
            encoded = self.tokenizer.encode_batch([item[1] for item in batch])
            feed = {
                'input_ids': np.asarray([item.ids for item in encoded], dtype=np.int64),
                'attention_mask': np.asarray([item.attention_mask for item in encoded], dtype=np.int64),
                'token_type_ids': np.asarray([item.type_ids for item in encoded], dtype=np.int64),
            }
            result = self.session.run(None, {name: feed[name] for name in self.inputs})[0]
            if result.ndim != 3 or result.shape[-1] != MODEL_DIMENSION:
                raise ValueError('语义模型输出维度不匹配')
            mask = feed['attention_mask'][:, :, None].astype(np.float32)
            pooled = (result * mask).sum(axis=1) / np.maximum(mask.sum(axis=1), 1e-9)
            norms = np.linalg.norm(pooled, axis=1, keepdims=True)
            if not np.isfinite(pooled).all() or (norms < 1e-9).any():
                raise ValueError('语义模型返回无效向量')
            pooled = pooled / norms
            for (index, _, key), vector in zip(batch, pooled):
                vectors[index] = vector.astype(np.float32)
                self.cache.execute('INSERT OR REPLACE INTO embeddings VALUES (?, ?, ?)', (key, vectors[index].tobytes(), time.time()))
            self.inferred_count += len(batch)
        # Bound persistent cache to 5000 vectors; only this private cache table is pruned.
        self.cache.execute('DELETE FROM embeddings WHERE key IN (SELECT key FROM embeddings ORDER BY used DESC LIMIT -1 OFFSET 5000)')
        self.cache.commit()
        return np.asarray(vectors, dtype=np.float32) if vectors else np.empty((0, MODEL_DIMENSION), dtype=np.float32)

    def close(self):
        self.cache.close()
