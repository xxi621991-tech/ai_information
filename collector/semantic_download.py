# 单独准备语义模型文件的脚本。
# 先将固定版本的模型文件写入本地，验证后才能供离线推理使用。
"""Explicit download of the pinned public model; never invoked by inference."""
from __future__ import annotations
import argparse
import json
from pathlib import Path
import sys
import tempfile
import requests
from semantic_model import MODEL_ID, MODEL_REVISION, MODEL_DIMENSION, MODEL_FILES, file_sha256, validate_model


# 分别准备本次模型需要的文件，再检查文件完整性。
def download(directory: Path) -> dict:
    directory.mkdir(parents=True, exist_ok=True)
    files = []
    for filename, (remote, expected, maximum) in MODEL_FILES.items():
        target = directory / filename
        if target.is_file() and target.stat().st_size <= maximum and file_sha256(target) == expected:
            files.append({'file':filename, 'sha256':expected, 'bytes':target.stat().st_size})
            continue
        url = f'https://huggingface.co/{MODEL_ID}/resolve/{MODEL_REVISION}/{remote}'
        temp_path = None
        try:
            print(f'正在下载并校验 {filename}', file=sys.stderr, flush=True)
            with requests.get(url, stream=True, timeout=(15, 45), headers={'User-Agent':'AIEventAggregation-ModelSetup/1.0'}) as response, tempfile.NamedTemporaryFile(dir=directory, prefix='.model-', delete=False) as output:
                response.raise_for_status()
                temp_path = Path(output.name)
                total = 0
                for chunk in response.iter_content(1024 * 1024):
                    total += len(chunk)
                    if total > maximum:
                        raise ValueError('下载模型超过固定文件大小上限')
                    output.write(chunk)
            if file_sha256(temp_path) != expected:
                raise ValueError(f'{filename} 的SHA-256与固定官方版本不一致')
            temp_path.replace(target)
            files.append({'file':filename, 'sha256':expected, 'bytes':total})
        finally:
            if temp_path is not None and temp_path.exists():
                temp_path.unlink()
    manifest = {'id':MODEL_ID,'revision':MODEL_REVISION,'dimension':MODEL_DIMENSION,'maxSequenceLength':128,'pooling':'attention-mask mean + L2 normalization','license':'Apache-2.0','files':files}
    (directory/'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
    validate_model(directory)
    return manifest


def main():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, 'reconfigure'): stream.reconfigure(encoding='utf-8', errors='strict')
    parser = argparse.ArgumentParser()
    parser.add_argument('--model-dir', type=Path, default=Path(__file__).resolve().parent.parent/'backend/data/semantic-model')
    args = parser.parse_args()
    try:
        print(json.dumps(download(args.model_dir.resolve()), ensure_ascii=False))
    except Exception as error:
        print(f'模型安装失败：{type(error).__name__}: {error}', file=sys.stderr)
        return 2
    return 0

if __name__ == '__main__':
    raise SystemExit(main())
