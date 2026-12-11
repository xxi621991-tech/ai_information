import copy
import math
import unittest
from datetime import datetime
import numpy as np
from semantic_cluster import cluster, validate_request, products, conflict, title_key
from semantic_model import MODEL_DIMENSION


def row(identifier,title='OpenAI releases GPT-4o multimodal model',summary='A new text image and voice model.',event=None,published='2026-11-20T12:00:00Z',content_hash=None):
    return {'id':identifier,'eventId':event or identifier,'title':title,'summary':summary,'contentHash':content_hash,
        'publishedAt':published,'collectedAt':'2026-11-21T00:00:00Z','sourceId':'fixture','url':f'https://example.com/synthetic/{identifier}'}


def payload(rows,threshold=.84):
    return {'schemaVersion':1,'algorithmVersion':'semantic-v1','windowHours':168,'threshold':threshold,'documents':rows}


class FakeEncoder:
    def __init__(self, vectors=None):self.vectors=vectors
    def encode(self,texts):
        if self.vectors is not None:return np.asarray(self.vectors,dtype=np.float32)
        output=np.zeros((len(texts),MODEL_DIMENSION),dtype=np.float32)
        output[:,0]=1
        return output


class SemanticLogicTest(unittest.TestCase):
    def test_high_semantic_similarity_merges_distinct_titles_and_retains_all_ids(self):
        data=payload([row(1),row(2,'OpenAI推出GPT-4o多模态模型')])
        result=cluster(data,FakeEncoder())
        self.assertEqual(result['groups'][0]['articleIds'],[1,2])
        self.assertEqual(result['decisions'][1]['method'],'semantic')
        self.assertEqual(result['decisions'][1]['matchedArticleId'],1)

    def test_variant_and_version_conflicts_override_high_vectors(self):
        for first,second in [('GPT-4o发布','GPT-4o mini发布'),('Gemini 2.5发布','Gemini 3.0发布'),('DeepSeek-R1发布','DeepSeek-V3发布'),('Claude 3.5 Sonnet发布','Claude 3.5 Haiku发布')]:
            with self.subTest(first=first,second=second):
                result=cluster(payload([row(1,first),row(2,second)]),FakeEncoder())
                self.assertEqual(len(result['groups']),2)

    def test_action_conflicts_override_high_vectors(self):
        for second in ['GPT-4o价格下调','GPT-4o基准测试发布']:
            result=cluster(payload([row(1,'GPT-4o模型发布'),row(2,second)]),FakeEncoder())
            self.assertEqual(len(result['groups']),2)

    def test_time_window_also_applies_to_exact_titles_and_content(self):
        data=payload([row(1,published='2026-01-01T00:00:00Z',content_hash='a'*64),row(2,published='2026-11-20T00:00:00Z',content_hash='a'*64)])
        self.assertEqual(len(cluster(data,FakeEncoder())['groups']),2)

    def test_long_full_content_hash_preserves_both_sources_as_exact_content(self):
        data=payload([row(1,'OpenAI releases GPT-4o',content_hash='a'*64),row(2,'GPT-4o全新模型上线',content_hash='a'*64)])
        result=cluster(data,FakeEncoder())
        self.assertEqual(result['groups'][0]['articleIds'],[1,2])
        self.assertEqual(result['decisions'][1]['method'],'exact_content')

    def test_complete_link_prevents_transitive_bridge(self):
        angle=math.acos(.9)
        vectors=np.zeros((3,MODEL_DIMENSION),dtype=np.float32)
        for index in range(3):vectors[index,:2]=[math.cos(index*angle),math.sin(index*angle)]
        rows=[row(1,'GPT-4o arrival for voice'),row(2,'New GPT-4o multimodal model'),row(3,'GPT-4o model with images')]
        result=cluster(payload(rows),FakeEncoder(vectors))
        self.assertEqual([group['articleIds'] for group in result['groups']],[[1,2],[3]])

    def test_existing_event_is_atomic_and_conflict_freezes_expansion(self):
        data=payload([row(1,'GPT-4o模型发布',event=9),row(2,'GPT-4o mini模型发布',event=9),row(3,'OpenAI发布GPT-4o')])
        result=cluster(data,FakeEncoder())
        self.assertEqual([group['articleIds'] for group in result['groups']],[[1,2],[3]])
        self.assertTrue(result['groups'][0]['reviewRequired'])
        self.assertEqual(result['decisions'][1]['method'],'existing_event')
        self.assertEqual(result['decisions'][1]['score'],0)

    def test_input_order_does_not_change_partition_or_bridge(self):
        rows=[row(4,'OpenAI推出GPT-4o'),row(2,'GPT-4o模型正式发布'),row(8,'GPT-4o全新多模态模型上线')]
        first=cluster(payload(rows),FakeEncoder());second=cluster(payload(list(reversed(rows))),FakeEncoder())
        self.assertEqual(first['groups'],second['groups']);self.assertEqual(first['decisions'],second['decisions'])
        self.assertEqual(first['groups'][0]['representativeArticleId'],2)

    def test_generic_empty_title_does_not_merge_by_exact_equality(self):
        result=cluster(payload([row(1,'每日AI资讯速递',''),row(2,'每日AI资讯速递','')]),FakeEncoder())
        self.assertEqual(len(result['groups']),2)

    def test_missing_publication_uses_collected_only_for_algorithm(self):
        rows=[row(1,published=None),row(2,'GPT-4o模型正式上线',published=None)]
        original=copy.deepcopy(rows)
        result=cluster(payload(rows),FakeEncoder())
        self.assertEqual(len(result['groups']),1)
        self.assertEqual(rows,original)
        self.assertIsNone(rows[0]['publishedAt'])

    def test_versions_in_summary_do_not_override_title_subject(self):
        rows=[row(1,'Gemini 3.0正式发布','Gemini 3.0比Gemini 2.5更强'),row(2,'Google releases Gemini 3.0','The new model improves Gemini 2.5')]
        self.assertEqual(len(cluster(payload(rows),FakeEncoder())['groups']),1)

    def test_protocol_rejects_duplicate_ids_nan_missing_dates_and_oversized_fields(self):
        invalid=[payload([row(1),row(1)]),payload([row(1)],float('nan')),payload([{**row(1),'collectedAt':'2026-11-21'}]),payload([{**row(1),'title':'x'*501}]),payload([{**row(1),'id':True}]),payload([{**row(1),'contentHash':'not a hash'}])]
        for item in invalid:
            with self.subTest(item=str(item)[:60]),self.assertRaises(ValueError):validate_request(item)

    def test_mixed_chinese_english_product_boundaries(self):
        self.assertEqual(products('全新GPT-4o模型'),{'gpt':{'4o'}})
        self.assertEqual(products('Qwen3正式开源'),{'qwen':{'3'}})
        self.assertEqual(products('Claude Sonnet 4.5发布'),{'claude':{'4.5:sonnet'}})

    def test_empty_snapshot_returns_empty_complete_plan(self):
        result=cluster(payload([]),FakeEncoder())
        self.assertEqual(result['groups'],[]);self.assertEqual(result['decisions'],[])

if __name__=='__main__':unittest.main()
