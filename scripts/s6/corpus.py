"""Deterministic corpus and user dataset generator for S6 verification.

Fixed random seed ensures identical documents, sizes, and queries across all
four S6-01 benchmark columns and reruns.
"""
import random

SEED = 20261228
USER_COUNT = 20
BASE_DOC_COUNT = 12
BATCH_DOC_COUNT = 24

TOPICS = [
    ("天文台观测归档", "observatory telemetry calibration", "望远镜光谱校正与暗场噪声抑制流程"),
    ("分布式索引引擎", "persistent indexing lease fencing", "租约续期、代次围栏与原子版本发布协议"),
    ("混合检索路由", "hybrid bm25 vector retrieval", "中文双字三字分词、倒排评分与向量召回融合"),
    ("网关流式代理", "streaming sse gateway backpressure", "流式透传、背压有界缓冲与客户端断开取消传播"),
    ("最小权限治理", "least privilege postgres roles", "分服务数据库账号隔离与零越权边界校验"),
    ("工作流编排器", "stateful workflow checkpoint recovery", "节点状态收敛、暂停等待输入与取消清理语义"),
]


def user_emails(count=USER_COUNT):
    return [f"user{i:02d}@s6.invalid" for i in range(1, count + 1)]


def build_base_corpus(doc_count=BASE_DOC_COUNT):
    """Return deterministic list of (filename, content_str, marker, query) tuples."""
    rng = random.Random(SEED)
    docs = []
    for i in range(1, doc_count + 1):
        zh_title, en_tag, zh_detail = TOPICS[(i - 1) % len(TOPICS)]
        marker = f"ARCHIVE_BASE_{i:03d}"
        paragraphs = [
            f"文档编号 {i:03d}：{zh_title}（{en_tag}），唯一归档标识为 {marker}。",
            f"核心规范说明：{zh_detail}。本项目第 {i:03d} 号技术归档编号确认为 {marker}。",
        ]
        # Deterministic padding (~2.8 KB per doc) to exercise multi-chunk splitting and real BGE embedding.
        for p in range(1, 13):
            code = rng.randint(10000, 99999)
            paragraphs.append(
                f"第 {p} 节实验记录（批次号 R-{i:02d}-{p:02d}-{code}）：在隔离测试环境中，"
                f"针对 {zh_title}（{en_tag}）开展标准回归核验，确认 {zh_detail} 的状态一致性、"
                f"吞吐稳定性与跨进程权限隔离均满足基线约束，参考索引标识 {marker}。"
            )
        content = "\n\n".join(paragraphs)
        query = f"第 {i:03d} 号 {zh_title} 的唯一归档标识是什么？"
        docs.append((f"base_{i:03d}.txt", content, marker, query))
    return docs


def build_indexing_batch(doc_count=BATCH_DOC_COUNT, round_tag="r1"):
    """Return deterministic batch of documents for S6-01 parallel indexing load."""
    rng = random.Random(SEED + 1001)
    docs = []
    for i in range(1, doc_count + 1):
        zh_title, en_tag, zh_detail = TOPICS[(i + 2) % len(TOPICS)]
        marker = f"BATCH_{round_tag.upper()}_{i:03d}"
        paragraphs = [
            f"并行索引样本 {i:03d}：{zh_title}（{en_tag}），样本标识 {marker}。",
        ]
        for p in range(1, 15):
            token = rng.randint(100000, 999999)
            paragraphs.append(
                f"段落 {p:02d}（校验码 {token}）：本段落用于测试 {zh_title} 在真实本地 BGE-small-zh-v1.5 "
                f"向量编码与 BM25 全文倒排索引并发执行时的 CPU、内存、GC 暂停与数据库连接隔离表现，"
                f"确保 {zh_detail} 保持可复现性并关联标识 {marker}。"
            )
        content = "\n\n".join(paragraphs)
        docs.append((f"batch_{round_tag}_{i:03d}.txt", content, marker))
    return docs
