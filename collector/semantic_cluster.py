# 接收一批报道，产出拟合并的事件组和判断依据。
# Python 计算计划，更新事件归属由 Java 校验后执行。
"""Conservative semantic event grouping over a Java-owned article snapshot.

Every semantic decision uses a real normalized multilingual sentence embedding.
Existing event membership is atomic: this tool proposes merges, never splits or deletes.
"""
from __future__ import annotations
import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import math
from pathlib import Path
import re
import sys
import unicodedata
from semantic_model import MODEL_ID, MODEL_REVISION, MODEL_DIMENSION, SentenceEncoder

ALGORITHM_VERSION = 'semantic-v1'
EXACT_ALGORITHM = 'exact-v1'
EXACT_MODEL_ID = 'builtin-exact-rules'
MAX_DOCUMENTS = 1000
MAX_INPUT_BYTES = 4 * 1024 * 1024
FAMILY_PATTERN = re.compile(r'(?<![a-z0-9])(?P<family>gpt[- ]?oss|chatgpt|gpt|gemini|claude|qwen|llama|deepseek|grok|mistral|dall[- ]?e|sora|whisper|flux)(?:[-\s]*(?P<before>sonnet|opus|haiku|pro|flash|mini|turbo|codex))?(?:[-\s]*v?(?P<version>r?\d+(?:[.\-]\d+)*(?:[a-z])?))?(?:[-\s]*(?P<after>sonnet|opus|haiku|pro|flash|mini|turbo|codex|max))?', re.I)
GENERIC_TITLE = re.compile(r'(?:每日|每天|今日|本周|一周|本月|早间|晚间|日报|周报|速递|快讯汇总|资讯汇总|新闻汇总)|(?:daily|weekly|monthly).{0,20}(?:digest|roundup|news)|(?:news|ai)\s+(?:digest|roundup)',re.I)
ACTIONS = [
    ('pricing', r'降价|涨价|定价|价格调整|价格下调|价格上调|price\s*(?:cut|drop|increase|reduction)|pricing'),
    ('funding', r'融资|募资|新一轮投资|funding|financ(?:ing|e)|rais(?:e[sd]?|ing)\s+(?:\$|\d|capital|fund)'),
    ('acquisition', r'收购|并购|acquir(?:e[sd]?|ing)|acquisition'),
    ('benchmark', r'评测|测评|跑分|基准测试|benchmark|evaluation|tested'),
    ('security', r'漏洞|泄露|安全事件|vulnerability|security\s+(?:flaw|breach)|data\s+leak'),
    ('partnership', r'合作协议|战略合作|partnership|partner(?:s|ed)?\s+with'),
    ('release', r'发布|推出|上线|开源|release[sd]?|launch(?:es|ed)?|introduc(?:e[sd]?|ing)|unveil(?:s|ed)?'),
]


def normalized(value: str) -> str:
    return unicodedata.normalize('NFKC', value).strip()


# 清洗标点和空白时保留小数点。
# 比如把 1.50 转成 150 会改变报道实际内容。
def precise_text(value: str) -> str:
    # Decimal punctuation is factual content: $1.50 must never become $150.
    return " ".join(normalized(value).casefold().split())


def title_key(value: str) -> str:
    return ''.join(character for character in normalized(value).casefold() if character.isalnum())


def timestamp(value, field: str, optional=False):
    if value is None and optional:
        return None
    if not isinstance(value,str) or not value or len(value)>64:
        raise ValueError(f'{field}必须是带时区的ISO时间')
    try:
        result = datetime.fromisoformat(value.replace('Z','+00:00'))
        if result.tzinfo is None:
            raise ValueError()
        return result.astimezone(timezone.utc)
    except (ValueError,OverflowError):
        raise ValueError(f'{field}必须是带时区的ISO时间') from None


# 识别文中常见的模型系列和版本，作为判断两篇报道说的是不是同一对象的依据之一。
def products(value: str) -> dict[str,set[str]]:
    found = defaultdict(set)
    for match in FAMILY_PATTERN.finditer(normalized(value).lower()):
        family = re.sub(r'[-\s]','',match.group('family'))
        if family == 'chatgpt': family = 'gpt'
        version = match.group('version') or ''
        variant = match.group('before') or match.group('after') or ''
        found[family].add(version + (':' + variant if variant else ''))
    return dict(found)


def action(value: str):
    for name, expression in ACTIONS:
        if re.search(expression,value,re.I):
            return name
    return None


@dataclass(frozen=True)
class Document:
    id: int
    event_id: int
    title: str
    summary: str
    content_hash: str | None
    published: datetime | None
    collected: datetime
    source_id: str
    url: str

    @property
    def effective_time(self): return self.published or self.collected

    @property
    def generic(self): return bool(GENERIC_TITLE.search(self.title))

    @property
    def anchors(self): return products(self.title) or products(self.summary)

    @property
    # 日报等标题可能每天相同，遇到这类标题且有摘要时，用摘要提供更具体的比较内容。
    def embedding_text(self):
        # A repeated digest heading must not make unrelated daily stories look alike.
        if self.generic and self.summary:
            return self.summary
        return self.title + ('\n' + self.summary if self.summary else '')


# 验证请求版本、模式、相似度阈值、比较时间范围和文章字段。
# 无效输入提前拒绝。
def validate_request(payload: dict) -> tuple[list[Document],float,float]:
    if not isinstance(payload,dict):raise ValueError('聚类输入必须是对象')
    mode=payload.get('mode','SEMANTIC')
    if mode not in ('SEMANTIC','EXACT'):raise ValueError('不支持的聚类模式')
    expected=EXACT_ALGORITHM if mode=='EXACT' else ALGORITHM_VERSION
    if payload.get('schemaVersion') != 1 or payload.get('algorithmVersion') != expected:
        raise ValueError('不支持的聚类输入协议或算法版本')
    threshold = payload.get('threshold',0.84)
    window = payload.get('windowHours',168)
    if type(threshold) not in (int,float) or not math.isfinite(threshold) or not 0.5 <= threshold <= 0.99:
        raise ValueError('threshold必须在0.5至0.99之间')
    if type(window) not in (int,float) or not math.isfinite(window) or not 1 <= window <= 720:
        raise ValueError('windowHours必须在1至720之间')
    rows = payload.get('documents')
    if not isinstance(rows,list) or len(rows)>MAX_DOCUMENTS:
        raise ValueError(f'documents最多{MAX_DOCUMENTS}条')
    documents=[]
    seen=set()
    for row in rows:
        if not isinstance(row,dict): raise ValueError('文章必须是JSON对象')
        identifier,event_id=row.get('id'),row.get('eventId')
        if type(identifier) is not int or identifier<=0 or identifier in seen or type(event_id) is not int or event_id<=0:
            raise ValueError('文章ID和事件ID必须是正整数且文章ID不能重复')
        seen.add(identifier)
        text_fields={}
        for name,limit in [('title',500),('summary',1200),('sourceId',100),('url',2048)]:
            value=row.get(name,'')
            if value is None and name=='summary':value=''
            if not isinstance(value,str) or len(value)>limit:raise ValueError(f'{name}类型或长度无效')
            text_fields[name]=normalized(value)
        if not text_fields['title']:raise ValueError('文章标题不能为空')
        content_hash=row.get('contentHash')
        if content_hash is not None and (not isinstance(content_hash,str) or not re.fullmatch('[0-9a-f]{64}',content_hash)):
            raise ValueError('contentHash必须是64位小写SHA-256')
        documents.append(Document(identifier,event_id,text_fields['title'],text_fields['summary'],content_hash,
            timestamp(row.get('publishedAt'),'publishedAt',True),timestamp(row.get('collectedAt'),'collectedAt'),text_fields['sourceId'],text_fields['url']))
    return sorted(documents,key=lambda item:item.id),float(threshold),float(window)


# 在比较相似度之前，先检查时间相隔太远、模型系列或版本不同、报道动作不同这些冲突。
def conflict(left:Document,right:Document,window_hours:float) -> str | None:
    if abs((left.effective_time-right.effective_time).total_seconds())>window_hours*3600:
        return '报道时间超过候选窗口'
    first,second=left.anchors,right.anchors
    if first and second:
        if not (first.keys() & second.keys()):return '标题产品主体不同'
        for family in first.keys() & second.keys():
            left_versions={item for item in first[family] if item}
            right_versions={item for item in second[family] if item}
            if left_versions and right_versions and not (left_versions & right_versions):
                return '标题产品版本或变体不同'
    left_action,right_action=action(left.title),action(right.title)
    if left_action and right_action and left_action!=right_action:
        return '标题描述的事件动作不同'
    return None


def cluster(payload:dict, encoder) -> dict:
    documents,threshold,window=validate_request(payload)
    exact=payload.get('mode','SEMANTIC')=='EXACT'
    vectors=None
    # 语义模式才加载向量结果。
    # 精确模式只采用链接入库之外的精确重复证据，聚类脚本中不使用向量。
    if not exact:
        import numpy as np
        vectors=encoder.encode([item.embedding_text for item in documents])
        if vectors.shape!=(len(documents),MODEL_DIMENSION) or not np.isfinite(vectors).all():raise ValueError('语义向量数量或维度无效')
    indices={item.id:index for index,item in enumerate(documents)}
    pairs={}
    rejected=Counter()

    # 对文章对复用已有比较结果。
    # 先排除冲突，再判断精确证据或向量相似度是否足以合并。
    def compare(left,right):
        key=(min(left.id,right.id),max(left.id,right.id))
        if key in pairs:return pairs[key]
        reason=conflict(left,right,window)
        score=0.0 if exact else max(0.0,min(1.0,float(np.dot(vectors[indices[left.id]],vectors[indices[right.id]]))))
        summary_same=precise_text(left.summary)==precise_text(right.summary)
        titles_same=(precise_text(left.title)==precise_text(right.title)) if exact else title_key(left.title)==title_key(right.title)
        if reason:
            result=(False,'',score,reason)
        elif left.content_hash and left.content_hash==right.content_hash:
            result=(True,'exact_content',1.0,'完整正文指纹相同，且时间与主体检查通过')
        elif not left.generic and not right.generic and len(title_key(left.title))>=12 and titles_same and (not left.summary or not right.summary or (summary_same if exact else score>=min(threshold,0.8))):
            result=(True,'exact_title',1.0,'具体标题一致，且时间、主体与摘要一致性检查通过')
        elif (left.generic and not left.summary) or (right.generic and not right.summary):
            result=(False,'',score,'通用标题缺少足够事件内容')
        elif not exact and score>=threshold:
            result=(True,'semantic',score,'语义相似度达到阈值，且时间、主体与动作检查通过')
        else:
            result=(False,'',score,'未找到精确重复证据' if exact else '语义相似度低于阈值')
        pairs[key]=result
        if not result[0]:rejected[result[3]]+=1
        return result

    atoms=defaultdict(list)
    for document in documents:atoms[document.event_id].append(document)
    groups=[]
    decisions={}
    for atom in sorted(atoms.values(),key=lambda items:items[0].id):
        representative=atom[0]
        reasons=set()
        for i,left in enumerate(atom):
            for right in atom[i+1:]:
                guard=conflict(left,right,window)
                if guard:reasons.add(guard)
        decisions[representative.id]={'articleId':representative.id,'matchedArticleId':None,'method':'singleton','score':0.0,'reason':'保留独立事件，尚无满足全部约束的其他报道'}
        for member in atom[1:]:
            decisions[member.id]={'articleId':member.id,'matchedArticleId':representative.id,'method':'existing_event','score':0.0,'reason':'保留数据库原有事件归属，未重新宣称算法匹配'}
        best=None
        if not reasons:
            for candidate in groups:
                if candidate['reviewReasons']:continue
                comparisons=[(left,right,compare(left,right)) for left in atom for right in candidate['members']]
                # 新分组与目标组的所有跨组文章对都须相容，避免 A 像 B、B 像 C 就误把不相似的 A 和 C 拼到一起。
                if all(item[2][0] for item in comparisons):
                    minimum=min(item[2][2] for item in comparisons)
                    if best is None or minimum>best[0]:best=(minimum,candidate,comparisons)
        if best is None:
            groups.append({'members':atom[:],'reviewReasons':sorted(reasons)})
        else:
            candidate=best[1]
            # Keep an explicit cross-event edge for every merge; Java checks the evidence graph.
            edge=max((item for item in best[2] if item[0].id==representative.id),key=lambda item:(item[2][2],-item[1].id))
            decisions[representative.id]={'articleId':representative.id,'matchedArticleId':edge[1].id,'method':edge[2][1],'score':round(edge[2][2],6),'reason':edge[2][3]}
            candidate['members'].extend(atom)
    output_groups=[]
    for group in groups:
        ids=sorted(item.id for item in group['members'])
        output_groups.append({'articleIds':ids,'representativeArticleId':ids[0],'reviewRequired':bool(group['reviewReasons']),'reviewReasons':group['reviewReasons']})
    return {'schemaVersion':1,'algorithmVersion':EXACT_ALGORITHM if exact else ALGORITHM_VERSION,'mode':'EXACT' if exact else 'SEMANTIC',
        'model':{'id':EXACT_MODEL_ID,'revision':EXACT_ALGORITHM,'dimension':0} if exact else {'id':MODEL_ID,'revision':MODEL_REVISION,'dimension':MODEL_DIMENSION},
        'groups':output_groups,'decisions':[decisions[identifier] for identifier in sorted(decisions)],
        'stats':{'articleCount':len(documents),'originalEventCount':len(atoms),'groupCount':len(groups),'mergedEventCount':len(atoms)-len(groups),'reviewGroupCount':sum(group['reviewRequired'] for group in output_groups),'pairComparisons':len(pairs),'rejectedReasons':dict(rejected),'threshold':threshold,'windowHours':window,'cacheHits':getattr(encoder,'cache_hits',0),'inferredCount':getattr(encoder,'inferred_count',0)}}


def strict_object(items):
    result={}
    for key,value in items:
        if key in result:raise ValueError('JSON字段不能重复')
        result[key]=value
    return result


# 从标准输入读取 Java 发来的快照。
# 语义模式准备模型，生成计划后通过标准输出返回 JSON。
def main():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, 'reconfigure'): stream.reconfigure(encoding='utf-8', errors='strict')
    parser=argparse.ArgumentParser()
    parser.add_argument('--model-dir',type=Path,required=True)
    args=parser.parse_args()
    encoder=None
    try:
        raw=sys.stdin.buffer.read(MAX_INPUT_BYTES+1)
        if len(raw)>MAX_INPUT_BYTES:raise ValueError('聚类输入超过4MiB')
        payload=json.loads(raw.decode('utf-8-sig'),object_pairs_hook=strict_object,parse_constant=lambda value:(_ for _ in ()).throw(ValueError('JSON数值必须有限')))
        validate_request(payload)
        if payload.get('mode','SEMANTIC')!='EXACT':encoder=SentenceEncoder(args.model_dir.resolve())
        result=cluster(payload,encoder)
        print(json.dumps(result,ensure_ascii=False,allow_nan=False))
        return 0
    except Exception as error:
        # Input article bodies and credentials are deliberately excluded from error output.
        if isinstance(error,(ValueError,FileNotFoundError,ImportError)):
            message=str(error) if not isinstance(error,FileNotFoundError) else '语义模型文件或元数据不存在'
        else:message='语义模型执行失败，请检查依赖和模型安装'
        print(f'{type(error).__name__}: {message}',file=sys.stderr)
        return 2
    finally:
        if encoder is not None:encoder.close()

if __name__=='__main__':
    raise SystemExit(main())
