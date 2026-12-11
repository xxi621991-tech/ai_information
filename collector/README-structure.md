# 离线事件结构化提取

这是有限词典、正则和分句范围构成的透明规则基线，版本为`rules-v1`，方法为`RULES`。不联网、不增加依赖或权重，不调用LLM，也不宣称通用NER或真实性核验能力。

## 输入与运行

在collector目录使用已有Python即可。PowerShell 7示例：

```powershell
Get-Content -LiteralPath input.json -Raw -Encoding utf8 | .\.venv\Scripts\python.exe extract_structure.py
.\.venv\Scripts\python.exe -m unittest discover -s tests -p test_structure.py -v
```

Java直接通过UTF-8 stdin发送JSON，不需要临时文件。stdout只有一个UTF-8 JSON对象；输入错误退出码为2，stdout为空，stderr给出不含正文的诊断。

输入为`{schemaVersion:1,extractorVersion:'rules-v1',method:'RULES',offsetUnit:'UNICODE_CODE_POINT',documents:[...]}`。每篇含articleId、inputHash、title、summary、content、contentStatus、truncated。inputHash是Java针对完整输入计算的SHA-256，Python校验格式后原样返回；Python不改写文章。

输入最多4MiB/500篇，标题500、摘要1200、正文12000个Unicode codepoints。Java以每批50篇调用，负责整体120秒进程超时。正文是否被截断由Java明确传入；Python不把采集时间或发布时间当作事件日期，也不会访问数据库。

## 输出与证据

输出保持相同协议头，results完整覆盖输入文章，每篇一条。status为EXTRACTED或EMPTY；truncated原样返回。数组为organizations、products、eventTypes、eventTimes、keyFacts和warnings。

每条Claim包括value、normalizedValue、modality和evidence。证据包含原字段field、原始字符串起止坐标[start,end)、原文quote。坐标单位是Unicode codepoint，Python原字符串直接切片；不先NFKC、删空格或替换标点后套坐标。Java应使用offsetByCodePoints并核对原文切片。emoji也占一个codepoint。

products另有attributes：family、version、variant。版本和变体只取同一次完整模型mention里的真实子串，不从另一句、另一产品或机构拼接。products.normalizedValue为null，原文value保持完整。机构normalizedValue仅来自明确受控别名，如谷歌→Google；产品品牌不用于反推机构，量子位等文章来源也不自动当事件主体。机构和产品字段表示文中提及，不等于自动主主体归属。

日期value是原文完整日期surface，normalizedValue为有效ISO日。日期evidence使用同一句完整动作原句，以便Java核对日期和事件动作。只支持明确的1900—2099年年月日、YYYY-MM-DD、YYYY/MM/DD及英语完整月份日期；缺年、相对日、无效日、单独文章元数据日期均不补猜。

keyFacts.value始终等于完整原句quote，不生成摘要、不改数字、不把截断片段冒充完整句。日期、类型和关键事实的证据最多600个codepoints；过长句保守跳过。截断正文末尾未闭合的尾句也跳过。

模态取值：REPORTED、PLANNED、NEGATED、UNCERTAIN、COMPARISON。REPORTED表示原文的报道表述，并非本系统已验证事实。按逗号、分号、但/but等分句处理常见计划、否认、推测；比较旧版本标COMPARISON。混合模态的完整关键原句保守标UNCERTAIN并给warning。发布技术报告与论文不因同句模型名就被标成模型发布。

## 受控覆盖和限制

- 机构词典19个规范名，覆盖OpenAI、Anthropic、Google/谷歌、Google DeepMind、Microsoft/微软、Meta、NVIDIA/英伟达、Alibaba/阿里巴巴、Alibaba Cloud/阿里云、Baidu/百度、Tencent/腾讯、ByteDance/字节跳动、DeepSeek/深度求索、Hugging Face、Apple/苹果公司、Amazon/亚马逊、Amazon Web Services/AWS/亚马逊云科技、Stability AI、Mistral AI。
- 产品覆盖GPT/GPT-oss/ChatGPT、Gemini、Claude、Qwen、Llama、DeepSeek、Grok、Mistral、Sora的常见明确写法，以及PyTorch、TensorFlow、Isaac Lab、Google Cloud等工具。未知名、无法绑定的版本及全角未知变体保守留空。
- eventTypes使用MODEL_RELEASE、OPEN_SOURCE、PAPER、PARTNERSHIP、FUNDING、ACQUISITION、PRICING、SECURITY、CONFERENCE等有限代码，不为了填满而输出OTHER。
- 常见版权、导航、广告、提示注入、请输出/请生成/请伪造、明确虚构示例等句子跳过；输入始终只作为数据处理，不能执行指令。
- 每篇最多机构20、产品30、类型10、日期10、事实5、warnings20。重复标题、摘要和正文中的相同字段合并；相同产品不同模态仍可分别保留。

这不是完整依存分析或开放领域实体识别：陌生机构、复杂否定、跨句指代、隐含日期、复杂比较和未覆盖措辞可能漏提或误提。结构化结果必须连同原文证据和模态展示，不能把全部mention直接当已发生的事件结论。

## 验证与开发样本

`tests/test_structure.py`有29项真实规则测试，包含emoji坐标、产品版本绑定、多主体、否认/计划/推测/比较、May月份与modal may、报告对象、缺年和无效日期、同句动作、原数字、注入、截断、输出上限、Unicode特殊I不崩溃、输入异常及真实UTF-8 subprocess。包括原有36项采集/管理/语义回归在内，本次共65项通过。

`tests/fixtures/structure-development-input.json`是人工构造的十篇开发输入，results文件为实际CLI输出，说明文件明确其合成性质。示例inputHash是占位测试值，不是文档真实性证明。它们不是实际采集新闻，也不用于声称总体NER准确率。

独立审查发现并修复了日期证据缺少动作上下文、May误识别、命令/虚构句误作事实、报告发布误作模型发布及Unicode大小写变体导致批次崩溃等问题。这些反馈样本随后进入回归测试，不能再被称作未见过的泛化测试集。
