# 本地语义向量与事件聚类

本模块以固定版本的真实多语言句向量模型计算余弦相似度，Python只输出分组计划；数据库归属、管理员权限、预览及事务应用由Java负责。不同来源的原文不会被此模块删除。

## 安装与离线运行

```powershell
cd collector
.\.venv\Scripts\python.exe -m pip install --index-url https://pypi.org/simple -r requirements-semantic-lock.txt
.\.venv\Scripts\python.exe semantic_download.py --model-dir ..\backend\data\semantic-model
```

requirements-semantic.txt固定三项直接依赖，requirements-semantic-lock.txt记录本次Python3.13实际安装的完整采集器+语义CPU环境。模型安装为显式操作，推理期间不连接模型服务、不隐式下载、不使用API密钥、torch或远程模型代码。模型与向量缓存存放在已忽略版本控制的backend/data/semantic-model。

- 模型：[sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2官方模型卡](https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2)。Apache-2.0许可，中英文多语言表示，384维。
- 固定revision：e8f8c211226b894fcb81acc59f3b34ba3efd5f42。
- 官方量化权重：onnx/model_quint8_avx2.onnx，118453870字节；SHA-256为98a01d88b7de996cdea58c32ca71208c09968d143798814b2ea09d3439dc334f。
- tokenizer.json为9081518字节，SHA-256为2c3387be76557bd40970cec13153b3bbf80407865484b209e655e5e4729076b8；其余官方配置也固定哈希。下载时和每次加载前校验，清单写入manifest.json。
- 按sentence_bert_config.json截断到128tokens；从tokenizer读取pad_id，执行attention-mask mean pooling及L2归一化，不把裸token向量冒充句向量。

## 算法边界

1. 输入按文章ID稳定排序。已有eventId下的文章作为不可拆的原子组；本轮只允许保守合并，不拆分或删除原归属。
2. 发布时间优先用于7天候选窗口；发布时间未知时仅在算法内部使用collectedAt，原publishedAt保持未知。
3. 标题主体优先于摘要主体，检测GPT/Gemini/Claude/Qwen/Llama/DeepSeek等常见模型的版本和mini/pro/flash/sonnet等变体差异，以及发布、定价、融资、收购、评测、安全、合作等明确动作冲突。规则覆盖有限，并非完整命名实体识别器。
4. 时间、版本、主体、动作检查也适用于具体标题相同或正文哈希相同的情况。正文哈希由Java仅针对足够长的完整正文计算；相同正文的不同来源仍保留为两篇原文。
5. 默认将标题与摘要送入句向量模型，余弦阈值为0.84。通用日报/周报类标题以摘要作为语义输入，缺少摘要时不因相同通用标题合并。标题相同只在足够具体且摘要相容时产生exact_title证据。
6. 每次合并要求新原子组与候选组所有成员都通过两两检查，即保守complete-link策略，避免A接近B、B接近C却把互不相近的A/C串在一起。
7. 原有组若有时间、版本或动作冲突，保留归属并标reviewRequired，不继续扩大该组。existing_event证据仅说明数据库原有归属，不当作算法命中或新合并依据。

这是一种有约束的语义聚类实现，仍可能漏并、误并。低于阈值时保留独立事件，不为凑成聚合而强制匹配。当前不支持将已有错误分组自动拆开。

## JSON进程协议

```powershell
.\.venv\Scripts\python.exe semantic_cluster.py --model-dir ..\backend\data\semantic-model < input.json
```

上例重定向适用于cmd/兼容shell；PowerShell可将UTF-8 JSON通过管道传入。Java使用UTF-8 stdin/stdout字节流。CLI对stdout/stderr显式使用UTF-8，标准输出只有一个JSON计划，错误退出码2且stdout为空。

输入字段：schemaVersion=1，algorithmVersion=semantic-v1，windowHours，threshold，以及documents数组。每篇含id、eventId、title、summary、可选contentHash、可空publishedAt、collectedAt、sourceId、url。脚本输入上限4MiB和1000篇；Java快照进一步限制为500篇。

输出字段：schemaVersion、algorithmVersion、model、groups、decisions、stats。groups完整覆盖输入且不拆原eventId；每组含articleIds、representativeArticleId（最小文章ID）、reviewRequired、reviewReasons。每篇有一条decision，method为singleton/existing_event/exact_title/exact_content/semantic，含matchedArticleId、0至1的score与中文reason。每次跨eventId合并均保留实际桥接证据，便于Java校验。

向量缓存为私有embeddings.sqlite，键含固定模型revision、输入版本和文本哈希，最多5000条float32向量；只保存向量而不缓存原文。ONNX最多4个CPU计算线程、16条一批。模型缺失或校验失败时明确报错，不退回字符规则冒充语义结果。

## 验证与实际限制

```powershell
.\.venv\Scripts\python.exe -m unittest discover -s tests -p test_semantic.py -v
.\.venv\Scripts\python.exe semantic_evaluate.py --model-dir ..\backend\data\semantic-model --output tests\fixtures\semantic-development-results.json
```

14项逻辑测试使用受控向量验证版本/动作/时间保护、完整链接防串联、已有分组保留、完整分区、顺序确定性、输入校验等算法规则；它们不被当作真实模型识别率。

真实模型开发集位于tests/fixtures/semantic-development.json，明确标记为人工构造的12对工程样本，结果存于semantic-development-results.json。本次11/12符合预期：中文改写与两组中英正例余弦约0.913至0.924并组，8个负例均拒绝；一组Qwen3英文改写正例余弦0.785599，低于默认0.84，保守保留单例。未通过降低阈值消除该漏并。评测脚本在有失败预期时退出1，是为了如实暴露该限制。

首次CPU实测两条句子含模型加载约1.175秒，输出2×384维；这一时延不是生产负载性能指标。上述小开发集参与实现检查，不能用11/12宣称真实新闻总体准确率，更不能写成论文泛化结论。正式算法实验仍需独立、足量、人工核验的真实事件标注集。

## 0.4.0独立精确模式

输入可指定mode=EXACT、algorithmVersion=exact-v1。此模式只使用完整正文指纹或具体标题及相容摘要的精确证据，保留小数点等数字标点，不调用SentenceEncoder、不读取模型权重。输出model为builtin-exact-rules/exact-v1/0，methods不得包含semantic。模式缺失时仍为SEMANTIC与semantic-v1，保持此前协议兼容。

两种模式共享时间、版本、动作保护、旧事件原子组、冲突冻结及complete-link；EXACT不会把不同措辞自动解释成同一事件，管理员需要语义匹配时应明确选择SEMANTIC。Java应用必须引用同mode预览并检查快照；模式由保存的预览决定，不能在应用阶段更换。
