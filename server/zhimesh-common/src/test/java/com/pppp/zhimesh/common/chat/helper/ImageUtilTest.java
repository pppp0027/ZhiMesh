package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.file.AliyunOssFileHelper;
import com.pppp.zhimesh.platform.file.AliyunOssFileOperator;
import com.pppp.zhimesh.platform.file.FileOperatorContext;
import com.pppp.zhimesh.platform.file.LocalFileOperator;
import com.pppp.zhimesh.platform.service.FileService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ImageUtilTest {

    private static final byte[] PNG_MAGIC = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02
    };
    private static final byte[] JPEG_MAGIC = new byte[]{
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10
    };
    private static final byte[] WEBP_MAGIC = new byte[]{
            'R', 'I', 'F', 'F', 0x24, 0x00, 0x00, 0x00, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' '
    };
    private static final byte[] GIF_MAGIC = new byte[]{
            'G', 'I', 'F', '8', '9', 'a', 0x01, 0x00
    };
    private static final byte[] BMP_MAGIC = new byte[]{
            'B', 'M', 0x10, 0x00
    };

    private Object previousContext;
    private FileService fileService;

    @BeforeEach
    void setUp() {
        previousContext = ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ApplicationContext context = mock(ApplicationContext.class);
        fileService = mock(FileService.class);
        when(context.getBean(FileService.class)).thenReturn(fileService);
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void detectsMimeTypeFromMagicBytesEvenWithoutExtension() {
        assertThat(ImageUtil.detectImageMimeType(PNG_MAGIC, null)).isEqualTo("image/png");
        assertThat(ImageUtil.detectImageMimeType(JPEG_MAGIC, "bin")).isEqualTo("image/jpeg");
        assertThat(ImageUtil.detectImageMimeType(WEBP_MAGIC, "")).isEqualTo("image/webp");
        assertThat(ImageUtil.detectImageMimeType(GIF_MAGIC, null)).isEqualTo("image/gif");
        assertThat(ImageUtil.detectImageMimeType(BMP_MAGIC, null)).isEqualTo("image/bmp");
    }

    @Test
    void fallsBackToExtensionWhenMagicBytesUnknownAndNeverReturnsOctetStream() {
        byte[] unknown = new byte[]{0x00, 0x01, 0x02};
        assertThat(ImageUtil.detectImageMimeType(unknown, "png")).isEqualTo("image/png");
        assertThat(ImageUtil.detectImageMimeType(unknown, ".JPG")).isEqualTo("image/jpeg");
        assertThat(ImageUtil.detectImageMimeType(unknown, "jpeg")).isEqualTo("image/jpeg");
        assertThat(ImageUtil.detectImageMimeType(unknown, "webp")).isEqualTo("image/webp");
        assertThat(ImageUtil.detectImageMimeType(unknown, "gif")).isEqualTo("image/gif");
        assertThat(ImageUtil.detectImageMimeType(unknown, "bmp")).isEqualTo("image/bmp");
        assertThat(ImageUtil.detectImageMimeType(unknown, "unknown")).isEqualTo("image/png");
    }

    @Test
    void convertsStoredImageUuidViaFileServiceWithAccurateMimeAndBase64() {
        String uuid = "12345678123442348123123456789012";
        when(fileService.readFileBytes(uuid)).thenReturn(Pair.of(WEBP_MAGIC, "webp"));

        List<Content> contents = ImageUtil.urlsToImageContent(List.of(uuid));

        assertThat(contents).hasSize(1);
        ImageContent imageContent = (ImageContent) contents.get(0);
        assertThat(imageContent.image().mimeType()).isEqualTo("image/webp");
        assertThat(imageContent.image().base64Data())
                .isEqualTo(Base64.getEncoder().encodeToString(WEBP_MAGIC));
        verify(fileService).readFileBytes(uuid);
    }

    @Test
    void passesThroughRemoteAndDataUrlsWithoutCallingFileService() {
        String remoteUrl = "https://cdn.example.com/demo/photo.png";
        List<Content> contents = ImageUtil.urlsToImageContent(List.of(remoteUrl));

        assertThat(contents).hasSize(1);
        ImageContent imageContent = (ImageContent) contents.get(0);
        assertThat(imageContent.image().url().toString()).isEqualTo(remoteUrl);
        verifyNoInteractions(fileService);
    }

    @Test
    void localFileOperatorReadsFullBytesReliably(@TempDir Path tempDir) throws Exception {
        byte[] payload = new byte[128 * 1024];
        System.arraycopy(PNG_MAGIC, 0, payload, 0, PNG_MAGIC.length);
        payload[payload.length - 1] = 0x7F;
        Path file = tempDir.resolve("sample.png");
        Files.write(file, payload);

        ZhiMeshFile adiFile = new ZhiMeshFile();
        adiFile.setUuid("12345678123442348123123456789012");
        adiFile.setExt("png");
        adiFile.setPath(file.toString());
        adiFile.setStorageLocation(ZhiMeshConstant.STORAGE_LOCATION_VALUE_LOCAL);

        byte[] read = new LocalFileOperator().readBytes(adiFile);
        assertThat(read).isEqualTo(payload);
        assertThat(FileOperatorContext.readBytes(adiFile)).isEqualTo(payload);
    }

    @Test
    void fileOperatorContextReadsAliyunOssObjectsViaHelper() {
        AliyunOssFileHelper ossHelper = mock(AliyunOssFileHelper.class);
        Object previousHelper = ReflectionTestUtils.getField(AliyunOssFileOperator.class, "aliyunOssFileHelper");
        AliyunOssFileOperator.init(ossHelper);
        try {
            ZhiMeshFile ossFile = new ZhiMeshFile();
            ossFile.setUuid("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
            ossFile.setExt("jpg");
            ossFile.setStorageLocation(ZhiMeshConstant.STORAGE_LOCATION_VALUE_ALI_OSS);
            when(ossHelper.readObj("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.jpg")).thenReturn(JPEG_MAGIC);

            byte[] read = FileOperatorContext.readBytes(ossFile);

            assertThat(read).isEqualTo(JPEG_MAGIC);
            verify(ossHelper).readObj("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.jpg");
        } finally {
            ReflectionTestUtils.setField(AliyunOssFileOperator.class, "aliyunOssFileHelper", previousHelper);
        }
    }
}
