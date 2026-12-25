package com.pppp.zhimesh;

import com.aliyun.oss.OSS;
import com.aliyun.oss.model.DeleteObjectsRequest;
import com.aliyun.oss.model.DeleteObjectsResult;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.common.platform.file.AliyunOssFileHelper;
import com.pppp.zhimesh.common.platform.file.AliyunOssFileOperator;
import com.pppp.zhimesh.common.platform.file.FileOperatorContext;
import com.pppp.zhimesh.common.platform.vo.AliOssConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class OssIntegrationTest extends ApplicationIntegrationTest {

    @Autowired AliyunOssFileHelper original;

    @Test
    void uploadedDocumentCanBeReadAndDeletedUsingThePersistedKey() throws Exception {
        var objects = new ConcurrentHashMap<String, byte[]>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] bytes = objects.get(exchange.getRequestURI().getPath().substring(1));
                exchange.sendResponseHeaders(bytes == null ? 404 : 200, bytes == null ? -1 : bytes.length);
                if (bytes != null) {
                    exchange.getResponseBody().write(bytes);
                }
            }
        });
        server.start();
        try {
            OSS sdk = mock(OSS.class);
            when(sdk.putObject(eq("test"), anyString(), any(InputStream.class))).thenAnswer(invocation -> {
                objects.put(invocation.getArgument(1), invocation.getArgument(2, InputStream.class).readAllBytes());
                return null;
            });
            when(sdk.doesObjectExist(eq("test"), anyString())).thenAnswer(invocation ->
                    objects.containsKey(invocation.getArgument(1, String.class)));
            when(sdk.deleteObjects(any())).thenAnswer(invocation -> {
                DeleteObjectsRequest deletion = invocation.getArgument(0);
                assertThat(deletion.getBucketName()).isEqualTo("test");
                deletion.getKeys().forEach(objects::remove);
                DeleteObjectsResult result = new DeleteObjectsResult();
                result.setDeletedObjects(deletion.getKeys());
                return result;
            });
            AliOssConfig settings = new AliOssConfig();
            settings.setBucketName("test");
            settings.setEndpoint("oss.example.test");
            var helper = spy(new AliyunOssFileHelper());
            ReflectionTestUtils.setField(helper, "client", sdk);
            ReflectionTestUtils.setField(helper, "configObj", settings);
            AliyunOssFileOperator.init(helper);
            var file = new ZhiMeshFile();
            file.setUuid(uuid());
            file.setStorageLocation(2);
            String key = file.getUuid() + ".txt";
            assertThat(helper.getUrl(key)).isEqualTo("https://test.oss.example.test/" + key);
            doReturn("http://127.0.0.1:" + server.getAddress().getPort() + "/" + key).when(helper).getUrl(key);
            byte[] content = "OSS 验证样本".getBytes(StandardCharsets.UTF_8);
            var upload = new MockMultipartFile("files", "sample.txt", "text/plain", content);
            var saved = new FileOperatorContext(2).save(upload, false, file.getUuid());
            file.setPath(saved.getLeft());
            file.setExt(saved.getRight());
            assertThat(FileOperatorContext.checkIfExist(file)).isTrue();
            assertThat(FileOperatorContext.getFileUrl(file)).isEqualTo(file.getPath());
            assertThat(FileOperatorContext.loadDocument(file).text()).isEqualTo("OSS 验证样本");
            FileOperatorContext.delete(file);
            assertThat(FileOperatorContext.checkIfExist(file)).isFalse();
            assertThat(objects).isEmpty();
        } finally {
            AliyunOssFileOperator.init(original);
            server.stop(0);
        }
    }
}
