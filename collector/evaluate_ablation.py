# 评估脚本。
# 将人工标注与算法输出进行对比，并输出聚类、字段提取和证据核对的统计。
"""Offline ablation & field-level evaluation toolkit for event clustering and structure extraction.

Supports:
1. `export`: Read-only HTTP export of real collected articles from the local backend into a blank
   annotation template (never touches H2 files directly).
2. `evaluate`: Pairwise Precision / Recall / F1 comparison between EXACT (rules-only) and
   SEMANTIC (rules + local ONNX MiniLM) across thresholds, plus per-field structure extraction
   accuracy, Unicode code-point evidence verification, and structured error case export.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
from itertools import combinations
import json
from pathlib import Path
import sys
import urllib.parse
import urllib.request

from extract_structure import EXTRACTOR_VERSION, extract as run_structure_extract
from semantic_cluster import (
    ALGORITHM_VERSION,
    EXACT_ALGORITHM,
    cluster as run_cluster,
    conflict,
    validate_request,
)
from semantic_model import MODEL_ID, MODEL_REVISION, SentenceEncoder

MAX_CONTENT_CODE_POINTS = 12000
MAX_TITLE_CODE_POINTS = 500
MAX_SUMMARY_CODE_POINTS = 1200
EVALUATED_FIELDS = ('organizations', 'products', 'eventTypes', 'eventTimes')


def _safe_div(numerator: int, denominator: int) -> float:
    return round(numerator / denominator, 4) if denominator else 0.0


def compute_prf(tp: int, fp: int, fn: int) -> dict:
    precision = _safe_div(tp, tp + fp)
    recall = _safe_div(tp, tp + fn)
    f1 = round((2 * precision * recall) / (precision + recall), 4) if (precision + recall) else 0.0
    return {
        'tp': tp,
        'fp': fp,
        'fn': fn,
        'precision': precision,
        'recall': recall,
        'f1': f1,
    }


# 把同一组中任意两篇文章变成一对，再比较预测结果和人工认为是同一事件的文章对。
def clusters_to_pairs(clusters: list[list[int]]) -> set[tuple[int, int]]:
    pairs: set[tuple[int, int]] = set()
    for group in clusters:
        unique_sorted = sorted(set(group))
        for left, right in combinations(unique_sorted, 2):
            pairs.add((left, right))
    return pairs


def _validate_gold_clusters(doc_ids: set[int], gold_clusters: list[list[int]]) -> list[list[int]]:
    seen: set[int] = set()
    normalized: list[list[int]] = []
    for cluster in gold_clusters:
        if not isinstance(cluster, list) or not cluster:
            raise ValueError('goldClusters 中每个事件组必须是非空文章 ID 列表')
        clean_group: list[int] = []
        for article_id in cluster:
            if type(article_id) is not int or article_id not in doc_ids:
                raise ValueError(f'goldClusters 包含未知文章 ID: {article_id}')
            if article_id in seen:
                raise ValueError(f'goldClusters 中文章 ID 重复出现: {article_id}')
            seen.add(article_id)
            clean_group.append(article_id)
        normalized.append(sorted(clean_group))
    # Any document omitted from goldClusters is treated as a singleton cluster.
    for remaining in sorted(doc_ids - seen):
        normalized.append([remaining])
    return normalized


def _clustering_doc(raw: dict) -> dict:
    doc_id = int(raw['id'])
    content = raw.get('content') or ''
    content_status = raw.get('contentStatus') or ('full' if len(content) >= 200 else 'summary_only')
    content_hash = raw.get('contentHash')
    if not content_hash and content_status == 'full' and len(' '.join(content.split())) >= 200:
        normalized = ' '.join(content.split())
        content_hash = hashlib.sha256(normalized.encode('utf-8')).hexdigest()
    return {
        'id': doc_id,
        # Force every article to start as its own singleton event so existing DB merges never leak.
        'eventId': doc_id,
        'title': raw.get('title') or '',
        'summary': raw.get('summary') or '',
        'contentHash': content_hash,
        'publishedAt': raw.get('publishedAt'),
        'collectedAt': raw.get('collectedAt') or datetime.now(timezone.utc).isoformat().replace('+00:00', 'Z'),
        'sourceId': raw.get('sourceId') or 'unknown',
        'url': raw.get('url') or f'https://example.invalid/articles/{doc_id}',
    }


def _pair_diagnostics(
    pair: tuple[int, int],
    doc_map: dict[int, dict],
    parsed_map: dict[int, object],
    vectors_map: dict[int, object] | None,
    window_hours: int,
) -> dict:
    left_id, right_id = pair
    left_raw = doc_map[left_id]
    right_raw = doc_map[right_id]
    cosine = None
    if vectors_map is not None:
        cosine = round(float(vectors_map[left_id] @ vectors_map[right_id]), 6)
    guard = conflict(parsed_map[left_id], parsed_map[right_id], window_hours)
    return {
        'pair': [left_id, right_id],
        'left': {
            'id': left_id,
            'sourceId': left_raw.get('sourceId'),
            'title': left_raw.get('title'),
            'publishedAt': left_raw.get('publishedAt'),
        },
        'right': {
            'id': right_id,
            'sourceId': right_raw.get('sourceId'),
            'title': right_raw.get('title'),
            'publishedAt': right_raw.get('publishedAt'),
        },
        'cosine': cosine,
        'guardConflict': guard,
    }


# 按多个模式或阈值分别计算聚类效果，保留误合并和漏合并的诊断信息。
def evaluate_clustering(
    documents: list[dict],
    gold_clusters: list[list[int]],
    encoder,
    window_hours: int = 168,
    thresholds: list[float] | None = None,
    max_error_cases: int = 50,
) -> dict:
    thresholds = thresholds or [0.78, 0.80, 0.82, 0.84, 0.86, 0.88]
    clustering_docs = [_clustering_doc(doc) for doc in documents]
    doc_map = {doc['id']: doc for doc in clustering_docs}
    normalized_gold = _validate_gold_clusters(set(doc_map), gold_clusters)
    gold_pairs = clusters_to_pairs(normalized_gold)
    all_pairs = set(combinations(sorted(doc_map), 2))

    base_request = {
        'schemaVersion': 1,
        'mode': 'SEMANTIC',
        'algorithmVersion': ALGORITHM_VERSION,
        'windowHours': window_hours,
        'threshold': thresholds[0],
        'documents': clustering_docs,
    }
    parsed_docs, _, _ = validate_request(base_request)
    parsed_map = {doc.id: doc for doc in parsed_docs}

    vectors_map = None
    if encoder is not None and parsed_docs:
        encoded = encoder.encode([doc.embedding_text for doc in parsed_docs])
        vectors_map = {doc.id: encoded[idx] for idx, doc in enumerate(parsed_docs)}

    def _score_plan(mode_name: str, threshold: float, plan: dict) -> dict:
        pred_clusters = [group['articleIds'] for group in plan['groups']]
        pred_pairs = clusters_to_pairs(pred_clusters)
        tp_pairs = sorted(gold_pairs & pred_pairs)
        fp_pairs = sorted(pred_pairs - gold_pairs)
        fn_pairs = sorted(gold_pairs - pred_pairs)
        tn_count = len(all_pairs - gold_pairs - pred_pairs)
        metrics = compute_prf(len(tp_pairs), len(fp_pairs), len(fn_pairs))
        metrics['tn'] = tn_count
        metrics['goldPositivePairs'] = len(gold_pairs)
        metrics['predictedPositivePairs'] = len(pred_pairs)
        metrics['predictedClusterCount'] = len(pred_clusters)
        return {
            'mode': mode_name,
            'threshold': threshold,
            'metrics': metrics,
            'stats': plan['stats'],
            'falseMerges': [
                _pair_diagnostics(pair, doc_map, parsed_map, vectors_map, window_hours)
                for pair in fp_pairs[:max_error_cases]
            ],
            'missedMerges': [
                _pair_diagnostics(pair, doc_map, parsed_map, vectors_map, window_hours)
                for pair in fn_pairs[:max_error_cases]
            ],
        }

    exact_request = {
        'schemaVersion': 1,
        'mode': 'EXACT',
        'algorithmVersion': EXACT_ALGORITHM,
        'windowHours': window_hours,
        'threshold': 0.84,
        'documents': clustering_docs,
    }
    exact_plan = run_cluster(exact_request, encoder=None)
    exact_result = _score_plan('EXACT', 0.84, exact_plan)

    semantic_runs = []
    if encoder is not None:
        for threshold in thresholds:
            sem_request = {
                'schemaVersion': 1,
                'mode': 'SEMANTIC',
                'algorithmVersion': ALGORITHM_VERSION,
                'windowHours': window_hours,
                'threshold': threshold,
                'documents': clustering_docs,
            }
            sem_plan = run_cluster(sem_request, encoder=encoder)
            semantic_runs.append(_score_plan('SEMANTIC', threshold, sem_plan))

    return {
        'documentCount': len(clustering_docs),
        'totalPairs': len(all_pairs),
        'goldClusterCount': len(normalized_gold),
        'goldPositivePairs': len(gold_pairs),
        'windowHours': window_hours,
        'exactBaseline': exact_result,
        'semanticThresholds': semantic_runs,
    }


def _structure_input_hash(title: str, summary: str, content: str, content_status: str) -> str:
    framed = 'rules-v1:raw-fields-v1:content-cp12000|' + ''.join(
        f'{len(val)}:{val}' for val in (title, summary, content, content_status)
    )
    return hashlib.sha256(framed.encode('utf-8')).hexdigest()


def _normalize_value(value: str) -> str:
    return ' '.join(str(value).strip().split()).casefold()


def _verify_evidence_item(doc_fields: dict[str, str], evidence: dict) -> bool:
    field = evidence.get('field')
    start = evidence.get('start')
    end = evidence.get('end')
    quote = evidence.get('quote')
    if field not in doc_fields or type(start) is not int or type(end) is not int or not isinstance(quote, str):
        return False
    source_text = doc_fields[field]
    if start < 0 or end > len(source_text) or start >= end:
        return False
    return source_text[start:end] == quote


# 按不同字段对照人工标签，并独立核对证据是否能从原文定位。
def evaluate_extraction(
    documents: list[dict],
    gold_extractions: dict[str, dict],
    include_non_reported_event_types: bool = False,
) -> dict:
    doc_by_id = {int(doc['id']): doc for doc in documents}
    target_ids = sorted(int(key) for key in gold_extractions)
    payload_docs = []
    source_texts_by_id: dict[int, dict[str, str]] = {}

    for article_id in target_ids:
        if article_id not in doc_by_id:
            raise ValueError(f'goldExtractions 包含未知文章 ID: {article_id}')
        raw = doc_by_id[article_id]
        raw_title = (raw.get('title') or '')[:MAX_TITLE_CODE_POINTS]
        raw_summary = (raw.get('summary') or '')[:MAX_SUMMARY_CODE_POINTS]
        full_content = raw.get('content') or ''
        truncated = len(full_content) > MAX_CONTENT_CODE_POINTS
        content = full_content[:MAX_CONTENT_CODE_POINTS]
        content_status = raw.get('contentStatus') or ('full' if full_content else 'summary_only')
        payload_docs.append({
            'articleId': article_id,
            'inputHash': _structure_input_hash(raw_title, raw_summary, full_content, content_status),
            'title': raw_title,
            'summary': raw_summary,
            'content': content,
            'contentStatus': content_status,
            'truncated': truncated,
        })
        source_texts_by_id[article_id] = {
            'title': raw_title,
            'summary': raw_summary,
            'content': content,
        }

    if not payload_docs:
        return {'evaluatedArticles': 0, 'fields': {}, 'evidenceVerification': {'verified': 0, 'total': 0, 'rate': 0.0}, 'errorCases': []}

    response = run_structure_extract({
        'schemaVersion': 1,
        'extractorVersion': EXTRACTOR_VERSION,
        'method': 'RULES',
        'offsetUnit': 'UNICODE_CODE_POINT',
        'documents': payload_docs,
    })

    counts = {field: {'tp': 0, 'fp': 0, 'fn': 0} for field in EVALUATED_FIELDS}
    evidence_verified = 0
    evidence_total = 0
    error_cases = []

    for result in response['results']:
        article_id = result['articleId']
        gold_row = gold_extractions.get(str(article_id), gold_extractions.get(article_id, {}))
        doc_fields = source_texts_by_id[article_id]

        # Verify code-point slices on every returned claim across all fields including keyFacts.
        for field_name in (*EVALUATED_FIELDS, 'keyFacts'):
            for claim in result.get(field_name, []):
                raw_evidence = claim.get('evidence')
                evidence_items = raw_evidence if isinstance(raw_evidence, list) else ([raw_evidence] if isinstance(raw_evidence, dict) else [])
                for item in evidence_items:
                    evidence_total += 1
                    if _verify_evidence_item(doc_fields, item):
                        evidence_verified += 1

        article_diffs = {}
        for field_name in EVALUATED_FIELDS:
            if field_name not in gold_row:
                continue
            gold_set = {_normalize_value(item) for item in gold_row[field_name] if str(item).strip()}
            pred_values = set()
            for claim in result.get(field_name, []):
                if field_name == 'eventTypes' and not include_non_reported_event_types:
                    if claim.get('modality') not in ('REPORTED', 'PLANNED'):
                        continue
                canonical = claim.get('normalizedValue') or claim.get('value')
                if canonical:
                    pred_values.add(_normalize_value(canonical))
            tp = len(gold_set & pred_values)
            fp_items = sorted(pred_values - gold_set)
            fn_items = sorted(gold_set - pred_values)
            counts[field_name]['tp'] += tp
            counts[field_name]['fp'] += len(fp_items)
            counts[field_name]['fn'] += len(fn_items)
            if fp_items or fn_items:
                article_diffs[field_name] = {'falsePositives': fp_items, 'missed': fn_items}

        if article_diffs:
            error_cases.append({
                'articleId': article_id,
                'title': doc_by_id[article_id].get('title'),
                'sourceId': doc_by_id[article_id].get('sourceId'),
                'diffs': article_diffs,
            })

    field_metrics = {
        field_name: compute_prf(counts[field_name]['tp'], counts[field_name]['fp'], counts[field_name]['fn'])
        for field_name in EVALUATED_FIELDS
    }
    total_tp = sum(item['tp'] for item in counts.values())
    total_fp = sum(item['fp'] for item in counts.values())
    total_fn = sum(item['fn'] for item in counts.values())

    return {
        'evaluatedArticles': len(payload_docs),
        'microOverall': compute_prf(total_tp, total_fp, total_fn),
        'fields': field_metrics,
        'evidenceVerification': {
            'verified': evidence_verified,
            'total': evidence_total,
            'rate': _safe_div(evidence_verified, evidence_total),
        },
        'errorCases': error_cases,
    }


def render_markdown_report(report: dict) -> str:
    lines = [
        '# 去重聚类与结构化提取消融评测报告',
        '',
        f"- 语料类型：`{report['corpusType']}`",
        f"- 评测时间：`{report['evaluatedAt']}`",
        f"- 模型：`{report['model']['id']}`（revision `{report['model']['revision']}`）",
        f"- 说明：{report['notice']}",
        '',
    ]
    clustering = report.get('clustering')
    if clustering:
        lines.extend([
            '## 1. 事件聚类对比（仅规则 EXACT vs 规则+语义 SEMANTIC）',
            '',
            f"样本共 {clustering['documentCount']} 篇报道、{clustering['totalPairs']} 个报道对，人工标注同事件对 {clustering['goldPositivePairs']} 对（{clustering['goldClusterCount']} 个事件组），候选窗口 {clustering['windowHours']} 小时。",
            '',
            '| 方法 | 阈值 | TP | FP（误并） | FN（漏并） | 精确率 P | 召回率 R | F1 | 预测事件数 |',
            '|---|---:|---:|---:|---:|---:|---:|---:|---:|',
        ])
        exact = clustering['exactBaseline']
        em = exact['metrics']
        lines.append(
            f"| 仅规则（EXACT） | - | {em['tp']} | {em['fp']} | {em['fn']} | {em['precision']:.4f} | {em['recall']:.4f} | {em['f1']:.4f} | {em['predictedClusterCount']} |"
        )
        for run in clustering['semanticThresholds']:
            sm = run['metrics']
            lines.append(
                f"| 规则+语义（SEMANTIC） | {run['threshold']:.2f} | {sm['tp']} | {sm['fp']} | {sm['fn']} | {sm['precision']:.4f} | {sm['recall']:.4f} | {sm['f1']:.4f} | {sm['predictedClusterCount']} |"
            )
        lines.append('')

    extraction = report.get('extraction')
    if extraction and extraction.get('evaluatedArticles', 0) > 0:
        ev = extraction['evidenceVerification']
        ov = extraction['microOverall']
        lines.extend([
            '## 2. 结构化提取字段核对与原文证据验证',
            '',
            f"- 已核对文章数：{extraction['evaluatedArticles']} 篇",
            f"- 原文证据坐标核验通过率：{ev['verified']}/{ev['total']}（{ev['rate']:.4f}）",
            '',
            '| 字段 | TP | FP（误提） | FN（漏提） | 精确率 P | 召回率 R | F1 |',
            '|---|---:|---:|---:|---:|---:|---:|',
        ])
        for field_name in EVALUATED_FIELDS:
            fm = extraction['fields'][field_name]
            lines.append(
                f"| `{field_name}` | {fm['tp']} | {fm['fp']} | {fm['fn']} | {fm['precision']:.4f} | {fm['recall']:.4f} | {fm['f1']:.4f} |"
            )
        lines.append(
            f"| **微平均（Micro Overall）** | {ov['tp']} | {ov['fp']} | {ov['fn']} | {ov['precision']:.4f} | {ov['recall']:.4f} | {ov['f1']:.4f} |"
        )
        lines.append('')
    return '\n'.join(lines)


def _validate_loopback_origin(base_url: str) -> str:
    parsed = urllib.parse.urlsplit(base_url)
    if parsed.scheme != 'http' or parsed.hostname not in {'127.0.0.1', 'localhost', '::1'}:
        raise ValueError('export 模式仅允许连接本机 HTTP 后端（127.0.0.1 / localhost）')
    return base_url.rstrip('/')


# 从本机网站导出待人工核对的文章样本，给标注者生成模板。
def export_annotation_template(base_url: str, output_path: Path, limit: int = 100) -> dict:
    origin = _validate_loopback_origin(base_url)
    with urllib.request.urlopen(f'{origin}/api/events', timeout=10) as resp:
        events = json.loads(resp.read().decode('utf-8'))

    articles_by_id: dict[int, dict] = {}
    for event in events:
        if len(articles_by_id) >= limit:
            break
        event_id = event['id']
        with urllib.request.urlopen(f'{origin}/api/events/{event_id}', timeout=10) as detail_resp:
            detail = json.loads(detail_resp.read().decode('utf-8'))
        for art in detail.get('articles', []):
            art_id = int(art['id'])
            if art_id in articles_by_id:
                continue
            articles_by_id[art_id] = {
                'id': art_id,
                'sourceId': art.get('sourceId'),
                'sourceName': art.get('sourceName'),
                'title': art.get('title') or '',
                'summary': art.get('summary') or '',
                'content': art.get('content') or '',
                'contentStatus': art.get('contentStatus') or 'summary_only',
                'publishedAt': art.get('publishedAt'),
                'collectedAt': art.get('collectedAt'),
                'url': art.get('url') or '',
            }
            if len(articles_by_id) >= limit:
                break

    template = {
        'corpusType': 'real_news_unannotated',
        'exportedAt': datetime.now(timezone.utc).isoformat().replace('+00:00', 'Z'),
        'instructions': (
            '人工核验后请将 corpusType 改为 real_news_annotated，把同一真实事件的文章 ID 填入 goldClusters，'
            '并按需在 goldExtractions 中填写每篇人工确认的机构、产品、事件类型与明确日期。'
        ),
        'documents': [articles_by_id[key] for key in sorted(articles_by_id)],
        'goldClusters': [],
        'goldExtractions': {},
    }
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(json.dumps(template, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return {'exportedArticles': len(template['documents']), 'output': str(output_path)}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description='事件聚类与结构化提取消融评测工具')
    subparsers = parser.add_subparsers(dest='command', required=True)

    exp = subparsers.add_parser('export', help='从本机运行中的后端只读导出真实文章标注模板')
    exp.add_argument('--api-base', default='http://127.0.0.1:8080')
    exp.add_argument('--limit', type=int, default=100)
    exp.add_argument('--output', type=Path, required=True)

    ev = subparsers.add_parser('evaluate', help='在人工标注数据集上运行 EXACT vs SEMANTIC 及字段核对评测')
    ev.add_argument('--dataset', type=Path, required=True)
    ev.add_argument('--model-dir', type=Path, required=True)
    ev.add_argument('--window-hours', type=int, default=168)
    ev.add_argument('--thresholds', default='0.78,0.80,0.82,0.84,0.86,0.88')
    ev.add_argument('--output', type=Path, required=True)
    ev.add_argument('--markdown', type=Path, default=None)

    args = parser.parse_args(argv)
    if args.command == 'export':
        summary = export_annotation_template(args.api_base, args.output, limit=args.limit)
        print(json.dumps(summary, ensure_ascii=False))
        return 0

    dataset = json.loads(args.dataset.read_text(encoding='utf-8-sig'))
    corpus_type = dataset.get('corpusType', 'unspecified')
    if corpus_type == 'real_news_unannotated':
        raise SystemExit('错误：输入文件尚未完成人工标注（corpusType=real_news_unannotated），请标注后再评测。')

    thresholds = [float(item.strip()) for item in args.thresholds.split(',') if item.strip()]
    encoder = SentenceEncoder(args.model_dir.resolve())
    try:
        clustering_report = evaluate_clustering(
            dataset['documents'],
            dataset.get('goldClusters', []),
            encoder=encoder,
            window_hours=args.window_hours,
            thresholds=thresholds,
        )
    finally:
        encoder.close()

    extraction_report = None
    if dataset.get('goldExtractions'):
        extraction_report = evaluate_extraction(dataset['documents'], dataset['goldExtractions'])

    notice = (
        '仅人工核验的真实新闻标注集结果可用于论文主体评测；合成样本结果不可冒充真实新闻总体准确率。'
        if corpus_type != 'real_news_annotated'
        else '基于人工核验真实新闻标注集生成的消融对比结果，请结合误并/漏并/漏提案例进行误差分析。'
    )
    report = {
        'corpusType': corpus_type,
        'evaluatedAt': datetime.now(timezone.utc).isoformat().replace('+00:00', 'Z'),
        'model': {'id': MODEL_ID, 'revision': MODEL_REVISION},
        'notice': notice,
        'clustering': clustering_report,
        'extraction': extraction_report,
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    if args.markdown is not None:
        args.markdown.parent.mkdir(parents=True, exist_ok=True)
        args.markdown.write_text(render_markdown_report(report) + '\n', encoding='utf-8')

    summary = {
        'corpusType': corpus_type,
        'exactF1': clustering_report['exactBaseline']['metrics']['f1'],
        'semanticBestF1': max((item['metrics']['f1'] for item in clustering_report['semanticThresholds']), default=0.0),
        'extractionMicroF1': extraction_report['microOverall']['f1'] if extraction_report else None,
    }
    print(json.dumps(summary, ensure_ascii=False))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
