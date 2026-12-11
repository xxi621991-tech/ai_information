# 读取已有语义聚类样本、运行算法并对照预期，可在调模型或条件后重跑验证。
"""Run the explicitly synthetic development cases through the real offline model."""
import argparse
import json
from pathlib import Path
import time
from semantic_cluster import cluster,validate_request,conflict
from semantic_model import SentenceEncoder,MODEL_ID,MODEL_REVISION


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--model-dir',type=Path,required=True)
    parser.add_argument('--fixture',type=Path,default=Path(__file__).parent/'tests/fixtures/semantic-development.json')
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args()
    fixture=json.loads(args.fixture.read_text(encoding='utf-8-sig'))
    encoder=SentenceEncoder(args.model_dir.resolve())
    started=time.monotonic();results=[]
    try:
        for case in fixture['cases']:
            rows=[]
            for index in range(2):
                date=case.get('dates',['2026-11-20T00:00:00Z']*2)[index]
                rows.append({'id':index+1,'eventId':index+1,'title':case['titles'][index],'summary':case['summaries'][index],
                    'sourceId':'synthetic','url':f'https://example.com/synthetic/{case["id"]}/{index}','publishedAt':date,'collectedAt':'2026-11-21T00:00:00Z'})
            request={'schemaVersion':1,'algorithmVersion':'semantic-v1','windowHours':168,'threshold':.84,'documents':rows}
            parsed,_,_=validate_request(request);vectors=encoder.encode([row.embedding_text for row in parsed])
            result=cluster(request,encoder);merged=len(result['groups'])==1
            results.append({'id':case['id'],'expectedSameEvent':case['sameEvent'],'merged':merged,'pass':merged==case['sameEvent'],'cosine':round(float(vectors[0]@vectors[1]),6),'guard':conflict(parsed[0],parsed[1],168),'decision':result['decisions'][1]})
    finally:encoder.close()
    output={'fixtureDescription':fixture['description'],'model':MODEL_ID,'revision':MODEL_REVISION,'threshold':.84,'seconds':round(time.monotonic()-started,3),'passed':sum(item['pass'] for item in results),'total':len(results),'results':results}
    args.output.write_text(json.dumps(output,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(json.dumps({'passed':output['passed'],'total':output['total'],'seconds':output['seconds']},ensure_ascii=False))
    return 0 if output['passed']==output['total'] else 1

if __name__=='__main__':raise SystemExit(main())
