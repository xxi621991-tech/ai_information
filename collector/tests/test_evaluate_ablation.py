"""Offline synthetic unit tests for evaluate_ablation.py (no real-news claims)."""
import unittest
import numpy as np

from evaluate_ablation import (
    clusters_to_pairs,
    compute_prf,
    evaluate_clustering,
    evaluate_extraction,
    render_markdown_report,
)


from semantic_model import MODEL_DIMENSION


class StubEncoder:
    def __init__(self, vectors):
        self._vectors = vectors
        self.cache_hits = 0
        self.inferred_count = len(vectors)

    def encode(self, texts):
        rows = []
        for text in texts:
            vec = np.zeros(MODEL_DIMENSION, dtype=np.float32)
            matched = None
            for key, value in self._vectors.items():
                if key in text:
                    matched = value
                    break
            if matched is None:
                vec[2] = 1.0
            else:
                vec[:len(matched)] = np.array(matched, dtype=np.float32)
            norm = float(np.linalg.norm(vec))
            rows.append(vec / norm if norm else vec)
        return np.vstack(rows)


class EvaluateAblationTest(unittest.TestCase):
    def test_pairwise_prf_and_ablation_show_semantic_gain_over_exact(self):
        docs = [
            {
                'id': 1,
                'sourceId': 'openai',
                'title': 'OpenAI introduces GPT-5.2 for developers',
                'summary': 'OpenAI released GPT-5.2 with faster reasoning.',
                'publishedAt': '2026-12-01T10:00:00Z',
                'collectedAt': '2026-12-01T11:00:00Z',
                'url': 'https://openai.com/news/gpt-5-2',
            },
            {
                'id': 2,
                'sourceId': 'qbitai',
                'title': 'OpenAI发布GPT-5.2模型，面向开发者开放',
                'summary': 'OpenAI正式推出GPT-5.2，推理速度大幅提升。',
                'publishedAt': '2026-12-01T12:00:00Z',
                'collectedAt': '2026-12-01T12:30:00Z',
                'url': 'https://www.qbitai.com/2026/12/1001.html',
            },
            {
                'id': 3,
                'sourceId': 'deepmind',
                'title': 'Google DeepMind unveils AlphaFold benchmark study',
                'summary': 'New protein structure evaluation results published today.',
                'publishedAt': '2026-12-01T14:00:00Z',
                'collectedAt': '2026-12-01T15:00:00Z',
                'url': 'https://deepmind.google/blog/alphafold-study',
            },
        ]
        encoder = StubEncoder({
            'GPT-5.2': [0.98, 0.20, 0.0],
            'AlphaFold': [0.0, 0.0, 1.0],
        })
        result = evaluate_clustering(
            docs,
            gold_clusters=[[1, 2], [3]],
            encoder=encoder,
            window_hours=168,
            thresholds=[0.84],
        )
        # EXACT cannot merge cross-lingual paraphrases (TP=0, FN=1), while SEMANTIC merges (1,2) (TP=1, FP=0, FN=0).
        self.assertEqual(result['exactBaseline']['metrics']['tp'], 0)
        self.assertEqual(result['exactBaseline']['metrics']['fn'], 1)
        self.assertEqual(len(result['exactBaseline']['missedMerges']), 1)

        sem = result['semanticThresholds'][0]
        self.assertEqual(sem['metrics']['tp'], 1)
        self.assertEqual(sem['metrics']['fp'], 0)
        self.assertEqual(sem['metrics']['fn'], 0)
        self.assertEqual(sem['metrics']['f1'], 1.0)

    def test_extraction_evaluation_scores_fields_and_verifies_evidence_offsets(self):
        docs = [
            {
                'id': 10,
                'sourceId': 'qbitai',
                'title': 'OpenAI于2026年12月1日正式发布GPT-5模型',
                'summary': 'OpenAI宣布在2026年12月1日发布新一代GPT-5模型。',
                'content': '2026年12月1日，OpenAI正式发布GPT-5模型，面向开发者开放API。',
                'contentStatus': 'full',
            }
        ]
        gold = {
            '10': {
                'organizations': ['OpenAI'],
                'products': ['GPT-5'],
                'eventTypes': ['MODEL_RELEASE'],
                'eventTimes': ['2026-12-01'],
            }
        }
        report = evaluate_extraction(docs, gold)
        self.assertEqual(report['evaluatedArticles'], 1)
        self.assertEqual(report['fields']['organizations']['f1'], 1.0)
        self.assertEqual(report['fields']['eventTypes']['f1'], 1.0)
        self.assertEqual(report['fields']['eventTimes']['f1'], 1.0)
        self.assertGreater(report['evidenceVerification']['total'], 0)
        self.assertEqual(report['evidenceVerification']['rate'], 1.0)

    def test_markdown_renderer_and_helper_math(self):
        self.assertEqual(clusters_to_pairs([[3, 1, 2]]), {(1, 2), (1, 3), (2, 3)})
        self.assertEqual(compute_prf(2, 1, 1)['f1'], 0.6667)
        md = render_markdown_report({
            'corpusType': 'synthetic_unit_test',
            'evaluatedAt': '2026-12-07T00:00:00Z',
            'model': {'id': 'test-model', 'revision': 'rev'},
            'notice': 'Synthetic test notice',
            'clustering': {
                'documentCount': 2,
                'totalPairs': 1,
                'goldClusterCount': 1,
                'goldPositivePairs': 1,
                'windowHours': 168,
                'exactBaseline': {'mode': 'EXACT', 'threshold': 0.84, 'metrics': {**compute_prf(0, 0, 1), 'predictedClusterCount': 2}},
                'semanticThresholds': [{'mode': 'SEMANTIC', 'threshold': 0.84, 'metrics': {**compute_prf(1, 0, 0), 'predictedClusterCount': 1}}],
            },
            'extraction': None,
        })
        self.assertIn('仅规则（EXACT）', md)
        self.assertIn('规则+语义（SEMANTIC）', md)


if __name__ == '__main__':
    unittest.main()
