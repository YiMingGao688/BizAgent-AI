-- 只标记已发布版本的独立 BM25 索引进度，已有稠密向量无需重建。
ALTER TABLE kb_version ADD COLUMN keyword_indexed BOOLEAN NOT NULL DEFAULT FALSE
    COMMENT '该版本已使用当前索引格式写入 Milvus 关键词集合';
