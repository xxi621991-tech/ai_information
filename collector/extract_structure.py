# 结构化提取的命令行入口。
# 接收 Java 传入的文章列表，调用中文和英文规则，再按同一协议回传。
"""UTF-8 subprocess boundary for finite, offline structure rules."""
from __future__ import annotations
import json
import re
import sys
from structure_rules import extract_document

EXTRACTOR_VERSION = 'rules-v1'
MAX_INPUT_BYTES = 4 * 1024 * 1024


def strict_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError('JSON字段不能重复')
        result[key] = value
    return result


# 先检查协议、输入文章数量、编号、指纹和每个字段的范围，让后面的规则只面对约定的数据。
def validate_request(payload):
    if not isinstance(payload, dict) or type(payload.get('schemaVersion')) is not int or payload.get('schemaVersion') != 1 or payload.get('extractorVersion') != EXTRACTOR_VERSION or payload.get('method') != 'RULES' or payload.get('offsetUnit') != 'UNICODE_CODE_POINT':
        raise ValueError('不支持的结构化提取协议、版本或坐标单位')
    documents = payload.get('documents')
    if not isinstance(documents, list) or len(documents) > 500:
        raise ValueError('documents必须为最多500篇文章的数组')
    seen = set()
    for document in documents:
        if not isinstance(document, dict):
            raise ValueError('文章必须为JSON对象')
        identifier = document.get('articleId')
        if type(identifier) is not int or not 0 < identifier <= 9223372036854775807 or identifier in seen:
            raise ValueError('articleId必须为不重复的正整数')
        seen.add(identifier)
        if not isinstance(document.get('inputHash'), str) or not re.fullmatch(r'[0-9a-f]{64}', document['inputHash']):
            raise ValueError('inputHash必须为64位小写SHA-256')
        for name, limit in [('title', 500), ('summary', 1200), ('content', 12000)]:
            value = document.get(name)
            if not isinstance(value, str) or len(value) > limit:
                raise ValueError(f'{name}类型或长度无效')
            if any(0xD800 <= ord(character) <= 0xDFFF for character in value):
                raise ValueError('文本不能包含未配对的Unicode代理字符')
        if document.get('contentStatus') not in ('full', 'summary_only'):
            raise ValueError('contentStatus无效')
        if type(document.get('truncated')) is not bool:
            raise ValueError('truncated必须为布尔值')
    return documents


# 验证成功后逐篇运行规则，每篇生成自己的字段和证据，文章间的数据不会混用。
def extract(payload):
    documents = validate_request(payload)
    return {'schemaVersion': 1, 'extractorVersion': EXTRACTOR_VERSION, 'method': 'RULES', 'offsetUnit': 'UNICODE_CODE_POINT', 'results': [extract_document(document) for document in documents]}


# 从标准输入读取受限大小的 JSON，把正常结果写到标准输出，让后端能够解析。
def main():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, 'reconfigure'):
            stream.reconfigure(encoding='utf-8', errors='strict')
    try:
        raw = sys.stdin.buffer.read(MAX_INPUT_BYTES + 1)
        if len(raw) > MAX_INPUT_BYTES:
            raise ValueError('提取输入超过4MiB')
        payload = json.loads(raw.decode('utf-8-sig'), object_pairs_hook=strict_object, parse_constant=lambda value: (_ for _ in ()).throw(ValueError('JSON数值必须有限')))
        serialized = json.dumps(extract(payload), ensure_ascii=False, allow_nan=False)
        if len(serialized.encode('utf-8')) > 16 * 1024 * 1024:
            raise ValueError('提取输出超过16MiB')
        print(serialized)
        return 0
    except Exception as error:
        message = str(error) if isinstance(error, ValueError) else '提取执行失败，请检查输入协议与规则环境'
        print(f'{type(error).__name__}: {message}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
