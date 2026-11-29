package com.bizagent.knowledge.service;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;

/** MinIO S3 原件适配。对象名只由服务端生成，下载仍经应用鉴权。 */
@Component
@Profile("local & !demo & !prod & !production")
final class PdfObjects {
    private final MinioClient client;
    private final String bucket;
    private volatile boolean prepared;

    PdfObjects(Environment env) {
        String endpoint = env.getProperty("bizagent.knowledge.minio.url", "");
        String user = env.getProperty("BIZAGENT_MINIO_USER", "");
        String password = env.getProperty("BIZAGENT_MINIO_PASSWORD", "");
        bucket = env.getProperty("bizagent.knowledge.minio.bucket", "bizagent-pdf");
        if (endpoint.isBlank() || user.isBlank() || password.isBlank()) {
            client = null;
        } else {
            client = MinioClient.builder().endpoint(endpoint).credentials(user, password).build();
            client.setTimeout(5_000, 12_000, 12_000);
        }
    }

    /** 桶由本项目首次写入时创建，任一失败都会保留数据库可诊断状态。 */
    void put(String key, byte[] pdf) {
        try {
            prepare();
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(key).contentType("application/pdf")
                    .stream(new ByteArrayInputStream(pdf), (long) pdf.length, -1L).build());
        } catch (Exception failure) {
            throw new KnowledgeUnavailable("OBJECT_WRITE_FAILED");
        }
    }

    /** 防止外部对象损坏或被替换后在应用中读入超出约定的数据。 */
    byte[] read(String key) {
        requireClient();
        try (var object = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
            byte[] pdf = object.readNBytes(PdfText.MAX_BYTES + 1);
            if (pdf.length > PdfText.MAX_BYTES) throw new KnowledgeUnavailable("OBJECT_INVALID");
            return pdf;
        } catch (KnowledgeUnavailable invalid) {
            throw invalid;
        } catch (ErrorResponseException failure) {
            throw readFailure(failure);
        } catch (Exception failure) {
            throw new KnowledgeUnavailable("OBJECT_READ_FAILED");
        }
    }

    /** 提交前探测版本原件是否可读，避免下载文档或进行向量模型调用。 */
    void requireReadable(String key) {
        requireClient();
        try {
            var source = client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
            if (source.size() < 1 || source.size() > PdfText.MAX_BYTES) throw new KnowledgeUnavailable("OBJECT_INVALID");
        } catch (KnowledgeUnavailable invalid) {
            throw invalid;
        } catch (ErrorResponseException failure) {
            throw readFailure(failure);
        } catch (Exception failure) {
            throw new KnowledgeUnavailable("OBJECT_READ_FAILED");
        }
    }

    /** 不存在的原件与显式拒绝无需自动重试，存储服务故障保留临时分类。 */
    private KnowledgeUnavailable readFailure(ErrorResponseException failure) {
        return new KnowledgeUnavailable(switch (failure.errorResponse().code()) {
            case "NoSuchKey", "NoSuchBucket" -> "OBJECT_MISSING";
            case "AccessDenied", "InvalidAccessKeyId", "SignatureDoesNotMatch" -> "OBJECT_FORBIDDEN";
            default -> "OBJECT_READ_FAILED";
        });
    }

    /** 同一对象的多次删除可安全重放。 */
    void delete(String key) {
        requireClient();
        try {
            if (client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
            }
        } catch (Exception failure) {
            throw new KnowledgeUnavailable("OBJECT_DELETE_FAILED");
        }
    }

    private synchronized void prepare() throws Exception {
        requireClient();
        if (!prepared) {
            if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            }
            prepared = true;
        }
    }

    private void requireClient() {
        if (client == null) throw new KnowledgeUnavailable("OBJECT_UNCONFIGURED");
    }
}
