import copy
import unittest
from unittest.mock import patch
import collect
from semantic_cluster import cluster
from test_collect import RSS, BODY
from test_semantic import row, payload

class ConfiguredClient:
    def __init__(self):self.urls=[]
    def get(self,url):
        self.urls.append(url)
        return collect.Document(url,RSS if '/feed' in url else BODY.encode())

class AdminOperationsTest(unittest.TestCase):
    def test_configured_feed_and_name_reach_the_actual_request(self):
        client=ConfiguredClient()
        result=collect.collect('huggingface',1,client,feed_url='https://huggingface.co/blog/feed.xml?acceptance=1',source_name='HF验收来源')
        self.assertEqual(client.urls[0],'https://huggingface.co/blog/feed.xml?acceptance=1')
        self.assertEqual(result['sourceName'],'HF验收来源')
        self.assertEqual(result['feedUrl'],client.urls[0])
        self.assertEqual(len(result['articles']),1)

    def test_custom_feed_rejects_credentials_private_cross_source_and_wrong_paths(self):
        for url in ['http://www.qbitai.com/feed','https://127.0.0.1/feed','https://qbitai.com.evil.test/feed','https://user:pass@www.qbitai.com/feed','https://www.qbitai.com:8443/feed','https://www.qbitai.com/wp-admin/','https://huggingface.co/blog/feed.xml','https://www.qbitai.com/feed#fragment']:
            with self.subTest(url=url),self.assertRaises(collect.RetrievalError):collect.configured_feed_url('qbitai',url)

    def test_exact_mode_never_loads_or_calls_a_semantic_encoder(self):
        request=payload([row(1,content_hash='a'*64),row(2,'另一篇完整转载原文的标题',content_hash='a'*64)])
        request.update(mode='EXACT',algorithmVersion='exact-v1')
        with patch('semantic_cluster.SentenceEncoder',side_effect=AssertionError('must not load model')):
            result=cluster(request,None)
        self.assertEqual(result['model'],{'id':'builtin-exact-rules','revision':'exact-v1','dimension':0})
        self.assertEqual(result['groups'][0]['articleIds'],[1,2])
        self.assertEqual(result['decisions'][1]['method'],'exact_content')

    def test_exact_mode_does_not_treat_paraphrases_as_precise_duplicates(self):
        request=payload([row(1),row(2,'OpenAI推出GPT-4o多模态模型')]);request.update(mode='EXACT',algorithmVersion='exact-v1')
        self.assertEqual(len(cluster(request,None)['groups']),2)

    def test_exact_title_is_guarded_by_summary_time_and_version(self):
        request=payload([row(1),row(2)]);request.update(mode='EXACT',algorithmVersion='exact-v1')
        self.assertEqual(cluster(request,None)['decisions'][1]['method'],'exact_title')
        request['documents'][1]['summary']='Different actual event content'
        self.assertEqual(len(cluster(request,None)['groups']),2)
        request['documents'][1]['summary']=request['documents'][0]['summary']
        request['documents'][1]['publishedAt']='2025-01-01T00:00:00Z'
        self.assertEqual(len(cluster(request,None)['groups']),2)

    def test_exact_punctuation_must_not_turn_different_prices_into_duplicates(self):
        request=payload([row(1,'GPT-4o API pricing update announced',summary='GPT-4o API input now costs $1.50 per million tokens.'),row(2,'GPT-4o API pricing update announced',summary='GPT-4o API input now costs $150 per million tokens.')])
        request.update(mode='EXACT',algorithmVersion='exact-v1')
        self.assertEqual(len(cluster(request,None)['groups']),2)
        request['documents'][0].update(title='OpenAI announces $1.50 API pricing',summary='')
        request['documents'][1].update(title='OpenAI announces $150 API pricing',summary='')
        self.assertEqual(len(cluster(request,None)['groups']),2)

if __name__=='__main__':unittest.main()
