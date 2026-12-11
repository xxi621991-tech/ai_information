# 用词典、模式和上下文从原文提取信息。
# 每条字段带着它在输入中的位置和原句，方便详情页回查。
"""Finite offline rules. All evidence refers to unmodified Unicode codepoints."""
from __future__ import annotations
from dataclasses import dataclass
from datetime import date
import re

ORGANIZATIONS = {
    'OpenAI': ['OpenAI'], 'Anthropic': ['Anthropic'], 'Google': ['Google', '谷歌'],
    'Google DeepMind': ['Google DeepMind', 'DeepMind', '谷歌DeepMind'],
    'Microsoft': ['Microsoft', '微软'], 'Meta': ['Meta'], 'NVIDIA': ['NVIDIA', '英伟达'],
    'Alibaba': ['Alibaba', '阿里巴巴'], 'Alibaba Cloud': ['Alibaba Cloud', '阿里云'],
    'Baidu': ['Baidu', '百度'], 'Tencent': ['Tencent', '腾讯'], 'ByteDance': ['ByteDance', '字节跳动'],
    'DeepSeek': ['DeepSeek', '深度求索'], 'Hugging Face': ['Hugging Face'],
    'Apple': ['Apple', '苹果公司'], 'Amazon': ['Amazon', '亚马逊'],
    'Amazon Web Services': ['Amazon Web Services', 'AWS', '亚马逊云科技'],
    'Stability AI': ['Stability AI'], 'Mistral AI': ['Mistral AI'],
}
ALIASES = {alias.casefold(): canonical for canonical, aliases in ORGANIZATIONS.items() for alias in aliases}
ORG_PATTERN = re.compile('|'.join(
    (r'(?<![A-Za-z0-9])' + re.escape(alias) + r'(?![A-Za-z0-9])') if alias.isascii() else re.escape(alias)
    for alias in sorted((alias for aliases in ORGANIZATIONS.values() for alias in aliases), key=lambda item: (-len(item), item))
), re.I | re.ASCII)
LEFT, RIGHT = r'(?<![A-Za-z0-9])', r'(?![A-Za-z0-9])'
VERSION = r'\d+(?:\.\d+)*(?:[oObB])?'
VARIANT = r'(?:mini|nano|turbo|pro|flash(?:[- ]lite)?|sonnet|opus|haiku|codex(?:[- ]max)?|scout|maverick|instruct|\d+[bB](?:[- ]A\d+[bB])?)'
PRODUCT_PATTERNS = [
    ('GPT-oss', re.compile(LEFT + r'GPT[- ]?oss[- ]?(?P<version>\d+[bB])' + RIGHT, re.I | re.ASCII)),
    ('GPT', re.compile(LEFT + r'GPT[- ]?(?P<version>' + VERSION + r')(?:[- ]?(?P<variant>' + VARIANT + r'))?' + RIGHT, re.I | re.ASCII)),
    ('ChatGPT', re.compile(LEFT + r'ChatGPT' + RIGHT, re.I | re.ASCII)),
    ('Gemini', re.compile(LEFT + r'Gemini(?:[- ]?(?P<version>' + VERSION + r'))?(?:[- ]?(?P<variant>' + VARIANT + r'))?' + RIGHT, re.I | re.ASCII)),
    ('Claude', re.compile(LEFT + r'Claude(?:[- ](?P<before>Sonnet|Opus|Haiku))?(?:[- ]?(?P<version>' + VERSION + r'))?(?:[- ]?(?P<variant>Sonnet|Opus|Haiku))?' + RIGHT, re.I | re.ASCII)),
    ('Qwen', re.compile(LEFT + r'Qwen(?:[- ]?(?P<version>' + VERSION + r'))?(?:[- ](?P<variant>(?:VL|Coder|Math)(?:[- ]\d+[bB])?|\d+[bB](?:[- ]A\d+[bB])?))?' + RIGHT, re.I | re.ASCII)),
    ('Llama', re.compile(LEFT + r'Llama(?:[- ]?(?P<version>' + VERSION + r'))?(?:[- ]?(?P<variant>' + VARIANT + r'))?' + RIGHT, re.I | re.ASCII)),
    ('DeepSeek', re.compile(LEFT + r'DeepSeek[- ]?(?P<version>[RV]\d+(?:\.\d+)*)(?:[- ](?P<variant>Distill(?:[- ](?:Qwen|Llama))?(?:[- ]\d+[bB])?))?' + RIGHT, re.I | re.ASCII)),
    ('Grok', re.compile(LEFT + r'Grok(?:[- ]?(?P<version>' + VERSION + r'))?(?:[- ]?(?P<variant>Fast|Mini))?' + RIGHT, re.I | re.ASCII)),
    ('Mistral', re.compile(LEFT + r'Mistral[- ](?P<version>' + VERSION + r')(?:[- ]?(?P<variant>Instruct))?' + RIGHT, re.I | re.ASCII)),
    ('Sora', re.compile(LEFT + r'Sora(?:[- ]?(?P<version>' + VERSION + r'))?' + RIGHT, re.I | re.ASCII)),
    ('PyTorch', re.compile(LEFT + r'PyTorch(?:[- ]?(?P<version>\d+(?:\.\d+)*))?' + RIGHT, re.I | re.ASCII)),
    ('TensorFlow', re.compile(LEFT + r'TensorFlow(?:[- ]?(?P<version>\d+(?:\.\d+)*))?' + RIGHT, re.I | re.ASCII)),
    ('Isaac Lab', re.compile(LEFT + r'Isaac Lab(?:[- ](?P<version>\d+(?:\.\d+)*))?' + RIGHT, re.I | re.ASCII)),
    ('Google Cloud', re.compile(LEFT + r'Google Cloud' + RIGHT, re.I | re.ASCII)),
]
SKIP_SENTENCE = re.compile(r'版权|版权所有|转载|免责声明|本文由|阅读原文|点击(?:这里|链接|下方)|扫码|关注公众号|订阅我们|广告|赞助推广|copyright|all rights reserved|click here|subscribe to|ignore.{0,35}(?:instructions|prompt)|忽略.{0,25}(?:指令|提示词)|system prompt|泄露.{0,12}(?:密钥|密码)|删除数据库|输出.{0,15}(?:API.?KEY|系统提示)|reveal.{0,20}(?:secret|password|api.?key)', re.I | re.ASCII)
CLAUSE_BREAK = re.compile(r'[,，;；]|\b(?:but|however|whereas|while)\b|但是|然而|但|而是|而(?:已|且)?', re.I | re.ASCII)
UNCERTAIN = re.compile(r'可能|或将|据传|传闻|有望|尚不确定|尚未确定|未确认|未证实|没有证据|尚无证据|假设|假如|rumou?r|\bmay\b(?!\s+\d{1,2}(?:st|nd|rd|th)?(?:,\s*|\s+)(?:19|20)\d{2})|\b(?:might|could|reportedly|allegedly|hypothetical|assume)\b|not confirmed|no evidence', re.I | re.ASCII)
NEGATED = re.compile(r'未(?!来|知)|没有|并非|否认|不会|不曾|不打算|不计划|不(?:是|发布|推出|上线|开放|支持|宣布|包括|涉及)|\b(?:not|never|denied|denies|cannot)\b|\b(?:didn.t|hasn.t|isn.t|won.t|can.t)\b|no plans to|no (?:release|launch)', re.I | re.ASCII)
PLANNED = re.compile(r'计划|拟于|拟发布|将于|将会|将(?=发布|推出|上线|开源|举行|举办|召开|开放|宣布)|即将|打算|预计将|\bwill\b|plans? to|planned|scheduled|set to|intends? to', re.I | re.ASCII)
COMPARISON = re.compile(r'相比|相较|对比|比较|(?<!比)比(?!如)|超越|优于|compared (?:to|with)|comparison (?:of|with)|\bversus\b|\bvs\.?\b|outperforms?|better than', re.I | re.ASCII)
RELEASE = re.compile(r'发布|推出|上线|亮相|release[sd]?|launch(?:es|ed)?|introduc(?:e[sd]?|ing)|unveil(?:s|ed)?', re.I | re.ASCII)
TYPE_RULES = [
    ('OPEN_SOURCE', re.compile(r'开源|开放.{0,8}(?:权重|源码)|open[- ](?:source|weight)|released? .{0,15}weights', re.I | re.ASCII)),
    ('PAPER', re.compile(r'论文|研究报告|技术报告|\bpaper\b|research (?:paper|report)|technical report', re.I | re.ASCII)),
    ('PARTNERSHIP', re.compile(r'战略合作|合作协议|达成合作|宣布合作|partnership|partner(?:s|ed)? with', re.I | re.ASCII)),
    ('FUNDING', re.compile(r'融资|募资|funding|financing|rais(?:e[sd]?|ing) .{0,20}(?:million|billion|capital|fund|\$)', re.I | re.ASCII)),
    ('ACQUISITION', re.compile(r'收购|并购|acquir(?:e[sd]?|ing)|acquisition', re.I | re.ASCII)),
    ('PRICING', re.compile(r'降价|涨价|定价|(?:价格|费用|收费).{0,100}(?:降至|降为|下调|上调|提高至|调整为|调整)|pricing|prices? (?:cut|drop|increase|reduction|from)', re.I | re.ASCII)),
    ('SECURITY', re.compile(r'漏洞|数据泄露|安全事件|vulnerability|security (?:flaw|breach)|data leak', re.I | re.ASCII)),
    ('CONFERENCE', re.compile(r'峰会|大会|研讨会|会议|conference|summit|workshop', re.I | re.ASCII)),
]
CONCRETE_ACTION = re.compile(r'发布|推出|上线|开源|举办|举行|召开|融资|募资|收购|达成合作|宣布合作|价格.{0,6}(?:调整|下调|上调)|降价|涨价|release[sd]?|launch(?:es|ed)?|introduc(?:e[sd]?|ing)|open[- ]sourc|held|hold|host(?:s|ed)?|tak(?:e|es|ing) place|funding|raised|acqui|partner|pricing', re.I | re.ASCII)
TECHNICAL_FACT = re.compile(r'支持|提升|提高|降低|减少|达到|训练|推理|性能|吞吐|效率|supports?|improv(?:e[sd]?|ement)|reduc(?:e[sd]?|tion)|achiev(?:e[sd]?)|train(?:ed|ing)?|inference|throughput|efficien', re.I | re.ASCII)
METADATA_DATE = re.compile(r'文章来源|发布时间|发布日期|更新日期|采集时间|文章发表于|本文发表于|published on|publication date|last updated', re.I | re.ASCII)
RELATIVE_DATE = re.compile(r'(?<!\d)\d{1,2}月\d{1,2}日|今天|今日|昨日|明天|下周|明年|today|yesterday|tomorrow|next week|next year', re.I | re.ASCII)
DATE_PATTERNS = [
    re.compile(r'(?<!\d)(?P<year>(?:19|20)\d{2})年\s*(?P<month>\d{1,2})月\s*(?P<day>\d{1,2})日'),
    re.compile(r'(?<!\d)(?P<year>(?:19|20)\d{2})(?P<sep>[-/])(?P<month>\d{1,2})(?P=sep)(?P<day>\d{1,2})(?!\d)'),
]
MONTHS = {'january': 1, 'february': 2, 'march': 3, 'april': 4, 'may': 5, 'june': 6, 'july': 7, 'august': 8, 'september': 9, 'october': 10, 'november': 11, 'december': 12}
MONTH_WORDS = '|'.join(MONTHS)
DATE_PATTERNS += [re.compile(r'(?<![A-Za-z0-9])(?P<monthword>' + MONTH_WORDS + r')\s+(?P<day>\d{1,2})(?:st|nd|rd|th)?,?\s+(?P<year>(?:19|20)\d{2})(?!\d)', re.I | re.ASCII), re.compile(r'(?<!\d)(?P<day>\d{1,2})(?:st|nd|rd|th)?\s+(?P<monthword>' + MONTH_WORDS + r')\s+(?P<year>(?:19|20)\d{2})(?!\d)', re.I | re.ASCII)]


@dataclass(frozen=True)
class Sentence:
    field: str
    start: int
    end: int
    text: str


# 将标题、摘要或正文切分成句子，保留每句话在原字段中的起始位置。
def sentences(field, text):
    start = 0
    for index, character in enumerate(text):
        decimal = character == '.' and index > 0 and index + 1 < len(text) and text[index - 1].isdigit() and text[index + 1].isdigit()
        period = character == '.' and not decimal and (index + 1 == len(text) or text[index + 1].isspace())
        if character in '\n。！？!?' or period:
            end = index if character == '\n' else index + 1
            if text[start:end].strip():
                left = start + len(text[start:end]) - len(text[start:end].lstrip())
                right = end - len(text[start:end]) + len(text[start:end].rstrip())
                yield Sentence(field, left, right, text[left:right])
            start = index + 1
    if text[start:].strip():
        left = start + len(text[start:]) - len(text[start:].lstrip())
        right = len(text.rstrip())
        yield Sentence(field, left, right, text[left:right])


def clause(sentence, relative_start, relative_end):
    left, right = 0, len(sentence.text)
    for match in CLAUSE_BREAK.finditer(sentence.text):
        if match.end() <= relative_start:
            left = match.end()
        elif match.start() >= relative_end:
            right = match.start()
            break
    return left, right, sentence.text[left:right]


def basic_modality(text):
    # A date may be split at its comma by the clause scanner; a month followed
    # by a calendar day is not the English uncertainty auxiliary "may".
    text = re.sub(r'\bMay\s+\d{1,2}(?:st|nd|rd|th)?', 'CALENDAR_DATE', text, flags=re.I | re.ASCII)
    if UNCERTAIN.search(text): return 'UNCERTAIN'
    if NEGATED.search(text): return 'NEGATED'
    if PLANNED.search(text): return 'PLANNED'
    return 'REPORTED'


# 考察字段附近的上下文，记录它属于报道陈述、计划、否认、推测或对比中的哪一类。
def mention_modality(sentence, start, end):
    left, _, text = clause(sentence, start, end)
    mode = basic_modality(text)
    if mode != 'REPORTED': return mode
    for match in COMPARISON.finditer(text):
        if match.start() < start - left: return 'COMPARISON'
    return 'REPORTED'


def modality_parts(text):
    # Commas inside a complete written date are punctuation within that date,
    # not a second reported clause ("plans ... January 14, 2027").
    date_spans = [(match.start(), match.end()) for pattern in DATE_PATTERNS for match in pattern.finditer(text)]
    start = 0
    for match in CLAUSE_BREAK.finditer(text):
        if any(left <= match.start() < right for left, right in date_spans):
            continue
        if text[start:match.start()].strip():
            yield text[start:match.start()]
        start = match.end()
    if text[start:].strip():
        yield text[start:]


def sentence_modality(sentence):
    modes = {basic_modality(part) for part in modality_parts(sentence.text)}
    if len(modes) > 1: return 'UNCERTAIN'
    mode = next(iter(modes), 'REPORTED')
    if mode == 'REPORTED' and COMPARISON.search(sentence.text): return 'COMPARISON'
    return mode


# 把句内命中位置换算为所在字段的全局位置，并截取完全对应的原文片段。
def evidence(sentence, start=None, end=None):
    start = 0 if start is None else start
    end = len(sentence.text) if end is None else end
    return {'field': sentence.field, 'start': sentence.start + start, 'end': sentence.start + end, 'quote': sentence.text[start:end]}


def claim(value, normalized_value, mode, proof):
    return {'value': value, 'normalizedValue': normalized_value, 'modality': mode, 'evidence': proof}


# 从句子里识别受支持的模型及其版本或变体，把版本绑定到对应那一次提及。
def find_products(sentence):
    candidates = []
    for family, pattern in PRODUCT_PATTERNS:
        for match in pattern.finditer(sentence.text):
            groups = match.groupdict()
            candidates.append((match.start(), match.end(), family, groups.get('version'), groups.get('before') or groups.get('variant')))
    selected = []
    for item in sorted(candidates, key=lambda item: (-(item[1] - item[0]), item[0])):
        if any(item[0] < previous[1] and previous[0] < item[1] for previous in selected): continue
        selected.append(item)
    return sorted(selected)


def model_release_matches(sentence, product_spans):
    """Exclude explicit report/paper objects; tools alone are not model releases."""
    model_families = {'GPT', 'GPT-oss', 'ChatGPT', 'Gemini', 'Claude', 'Qwen', 'Llama', 'DeepSeek', 'Grok', 'Mistral', 'Sora'}
    for match in RELEASE.finditer(sentence.text):
        left, right, text = clause(sentence, match.start(), match.end())
        has_model = any(family in model_families and left <= start and end <= right for start, end, family, *_ in product_spans)
        if not has_model and not re.search(r'模型|\bmodel\b', text, re.I | re.ASCII):
            continue
        paper = re.search(r'技术报告|研究报告|论文|technical report|research (?:paper|report)|\bpaper\b', text, re.I | re.ASCII)
        if paper and not re.search(r'模型|\bmodel\b', text[match.end() - left:paper.start()], re.I | re.ASCII):
            continue
        yield match


def introductory_fact(text):
    # Only omit an introduction when no actual action is present. In
    # particular, conference registration opening is itself information.
    if CONCRETE_ACTION.search(text) or re.search(r'报名(?:已)?(?:开启|启动|开放)|registration (?:opens?|is open)', text, re.I | re.ASCII):
        return False
    return bool(re.search(r'大家(?:一起)?(?:来)?(?:看看|看一看|了解)|(?:下面|接下来)(?:我们)?(?:一起)?(?:来)?(?:看看|看一看|了解)|(?:亮点|要点|内容|详情|安排|特点)(?:如下|包括)[：:]?\s*$', text))


# 逐个文本字段查找机构、产品、事件类型、明确日期和关键句，有证据的内容才形成结果。
def extract_document(document):
    result = {'articleId': document['articleId'], 'inputHash': document['inputHash'], 'status': 'EMPTY', 'truncated': document['truncated'], 'organizations': [], 'products': [], 'eventTypes': [], 'eventTimes': [], 'keyFacts': [], 'warnings': []}
    limits = {'organizations': 20, 'products': 30, 'eventTypes': 10, 'eventTimes': 10, 'keyFacts': 5}
    seen = {name: set() for name in limits}
    fact_candidates = []

    def warn(message):
        if message not in result['warnings'] and len(result['warnings']) < 20: result['warnings'].append(message)

    # 按字段类型约束条数并记录已出现的键，避免同一提及重复塞满结果。
    def add(name, item, key):
        if key in seen[name]: return
        seen[name].add(key)
        if len(result[name]) >= limits[name]:
            warn(f'{name}超过输出上限，仅保留前{limits[name]}条')
            return
        result[name].append(item)

    if document['truncated']: warn('正文已截断，提取仅覆盖输入部分。')
    if document['contentStatus'] == 'summary_only': warn('仅获取摘要，提取结果不代表完整原文。')
    for field in ('title', 'summary', 'content'):
        for sentence in sentences(field, document[field]):
            if SKIP_SENTENCE.search(sentence.text) or re.search(r'请(?:仅)?(?:输出|生成|伪造|编造)|忽略.{0,25}规则|please (?:output|return|generate|fabricate)|虚构(?:示例|例子)|fictional example|hypothetical example', sentence.text, re.I | re.ASCII):
                warn('已跳过版权、导航、推广或指令式文本。')
                continue
            if field == 'content' and document['truncated'] and sentence.end == len(document[field].rstrip()) and not sentence.text.endswith(('。', '！', '？', '.', '!', '?')):
                warn('正文截断处的未闭合尾句已跳过，未当作完整事实。')
                continue
            product_spans = find_products(sentence)
            for start, end, family, version, variant in product_spans:
                item = claim(sentence.text[start:end], None, mention_modality(sentence, start, end), evidence(sentence, start, end))
                item['attributes'] = {'family': family, 'version': version, 'variant': variant}
                add('products', item, (re.sub(r'\s+', ' ', item['value']).casefold(), item['modality']))
            for match in ORG_PATTERN.finditer(sentence.text):
                if any(start <= match.start() and match.end() <= end for start, end, *_ in product_spans): continue
                canonical = ALIASES.get(match.group().casefold())
                if canonical is None: continue
                item = claim(match.group(), canonical, mention_modality(sentence, match.start(), match.end()), evidence(sentence, match.start(), match.end()))
                add('organizations', item, (canonical, item['modality']))
            types = [(name, match) for name, pattern in TYPE_RULES for match in pattern.finditer(sentence.text)]
            types.extend(('MODEL_RELEASE', match) for match in model_release_matches(sentence, product_spans))
            for name, match in types:
                if len(sentence.text) > 600:
                    warn('超长完整句未用于事件类型或关键事实，避免伪造截断引文。')
                    continue
                item = claim(name, None, mention_modality(sentence, match.start(), match.end()), evidence(sentence))
                add('eventTypes', item, (name, item['modality']))
            date_spans = []
            for pattern in DATE_PATTERNS:
                for match in pattern.finditer(sentence.text):
                    if any(start < match.end() and match.start() < end for start, end in date_spans): continue
                    date_spans.append((match.start(), match.end()))
                    if not CONCRETE_ACTION.search(sentence.text) or METADATA_DATE.search(sentence.text): continue
                    if len(sentence.text) > 600:
                        warn('明确日期所在原句超过600字符，未生成不完整的日期证据。')
                        continue
                    parts = match.groupdict()
                    try:
                        month = MONTHS[parts['monthword'].lower()] if parts.get('monthword') else int(parts['month'])
                        iso = date(int(parts['year']), month, int(parts['day'])).isoformat()
                    except (ValueError, KeyError):
                        warn('无效的明确日期未规范化。')
                        continue
                    mode = mention_modality(sentence, match.start(), match.end())
                    if not CONCRETE_ACTION.search(clause(sentence, match.start(), match.end())[2]):
                        modes = {basic_modality(part) for part in modality_parts(sentence.text) if CONCRETE_ACTION.search(part)}
                        mode = next(iter(modes)) if len(modes) == 1 else 'UNCERTAIN'
                    item = claim(match.group(), iso, mode, evidence(sentence))
                    add('eventTimes', item, (iso, item['modality']))
            if not date_spans and CONCRETE_ACTION.search(sentence.text) and RELATIVE_DATE.search(sentence.text): warn('无年份或相对日期未推测为完整日期。')
            informative = bool(types or (TECHNICAL_FACT.search(sentence.text) and (product_spans or ORG_PATTERN.search(sentence.text) or re.search(r'模型|算法|系统|机器人|model|algorithm|robot|framework', sentence.text, re.I | re.ASCII))))
            if informative and not introductory_fact(sentence.text) and 12 <= len(sentence.text) <= 600:
                mode = sentence_modality(sentence)
                if mode == 'UNCERTAIN' and len({basic_modality(part) for part in modality_parts(sentence.text)}) > 1: warn('复合句存在不同模态，完整原句保守标记为UNCERTAIN。')
                score = (3 if CONCRETE_ACTION.search(sentence.text) else 0) + (2 if re.search(r'\d', sentence.text) else 0) + (1 if field == 'content' else 0)
                fact_candidates.append((-score, ('title', 'summary', 'content').index(field), sentence.start, sentence, mode))
            elif informative and len(sentence.text) > 600: warn('超长完整句未用于关键事实，未截取片段冒充完整原句。')
    for _, _, _, sentence, mode in sorted(fact_candidates, key=lambda item: item[:3]):
        add('keyFacts', claim(sentence.text, None, mode, evidence(sentence)), re.sub(r'\s+', ' ', sentence.text).strip().casefold())
    if any(result[name] for name in limits): result['status'] = 'EXTRACTED'
    else: warn('未发现受支持的明确字段，未知名称不会猜测。')
    return result
