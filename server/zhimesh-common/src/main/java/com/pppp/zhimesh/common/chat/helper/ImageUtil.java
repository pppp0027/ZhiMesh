package com.pppp.zhimesh.common.chat.helper;
import com.pppp.zhimesh.platform.util.SpringUtil;

import com.pppp.zhimesh.platform.service.FileService;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.List;

@Slf4j
public class ImageUtil {

    public static boolean isNotArgb(String imagePath) {
        try {
            // 读取图片
            BufferedImage image = ImageIO.read(new File(imagePath));
            // 获取图片的颜色模型
            int colorModel = image.getColorModel().getColorSpace().getType();
            if (colorModel != BufferedImage.TYPE_INT_ARGB) {
                return true;
            }
        } catch (IOException e) {
            log.error("isARGB error", e);
        }
        return false;
    }

    public static void rgbConvertToRgba(String rbgPath, String argbPath) {
        log.info("RGB convert to RGBA, rbgPath:{}, argbPath:{}", rbgPath, argbPath);
        try {
            // 读取RGB图片
            BufferedImage rgbImage = ImageIO.read(new File(rbgPath));

// Create an RGBA image with the same size as the original RGB image
            // 创建一个RGBA图片，与原始RGB图片大小相同
            BufferedImage rgbaImage = new BufferedImage(rgbImage.getWidth(), rgbImage.getHeight(), BufferedImage.TYPE_INT_ARGB);

            // 将RGB图片绘制到RGBA图片上，并设置透明度为不透明
            Graphics2D g = rgbaImage.createGraphics();
            g.drawImage(rgbImage, 0, 0, null);
            g.dispose();

// Save RGBA image
            // 保存RGBA图片
            ImageIO.write(rgbaImage, "png", new File(argbPath));

        } catch (IOException e) {
            log.error("error", e);
        }
    }

    public static File rgbConvertToRgba(File file, String rgbaPath) {
        try {
            BufferedImage image = ImageIO.read(file);

            // 获取图片的颜色模型
            int colorModel = image.getColorModel().getColorSpace().getType();
            if (colorModel != BufferedImage.TYPE_INT_ARGB) {
// Create an RGBA image with the same size as the original RGB image
                // 创建一个RGBA图片，与原始RGB图片大小相同
                BufferedImage rgbaImage = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);

                // 将RGB图片绘制到RGBA图片上，并设置透明度为不透明
                Graphics2D g = rgbaImage.createGraphics();
                g.drawImage(image, 0, 0, null);
                g.dispose();
// Save RGBA image
                // 保存RGBA图片
                ImageIO.write(rgbaImage, "png", new File(rgbaPath));

                return new File(rgbaPath);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return file;
    }

    /**
     * Converts image UUIDs (stored on local disk or Aliyun OSS via {@link FileService})
     * to base64 {@link ImageContent} with accurate MIME detection, while passing through
     * remote HTTP(S) / data URIs directly.
     */
    public static List<Content> urlsToImageContent(List<String> imageUrls) {
        if (CollectionUtils.isEmpty(imageUrls)) {
            return new ArrayList<>();
        }
        List<Content> result = new ArrayList<>();
        for (String imageUrl : imageUrls) {
            if (StringUtils.isBlank(imageUrl)) {
                continue;
            }
            String trimmed = imageUrl.strip();
            log.info("urlsToImageContent,imageUrl:{}", trimmed);
            if (isStoredImageUuid(trimmed)) {
                try {
                    Pair<byte[], String> fileData = SpringUtil.getBean(FileService.class).readFileBytes(trimmed);
                    byte[] fileBytes = fileData.getLeft();
                    if (fileBytes == null || fileBytes.length == 0) {
                        log.warn("urlsToImageContent skipped empty image file, uuid:{}", trimmed);
                        continue;
                    }
                    String mimeType = detectImageMimeType(fileBytes, fileData.getRight());
                    result.add(ImageContent.from(Base64.getEncoder().encodeToString(fileBytes), mimeType));
                } catch (Exception e) {
                    log.error("urlsToImageContent failed for stored image uuid:{}", trimmed, e);
                }
            } else {
                result.add(ImageContent.from(trimmed));
            }
        }
        return result;
    }

    /**
     * Detects image MIME type by inspecting file magic bytes first and falling back
     * to file extension mapping (avoids {@code MimetypesFileTypeMap} returning
     * {@code application/octet-stream} for PNG/WEBP/JPG).
     */
    public static String detectImageMimeType(byte[] bytes, String fileExt) {
        if (bytes != null) {
            if (bytes.length >= 8
                    && (bytes[0] & 0xFF) == 0x89
                    && bytes[1] == 0x50
                    && bytes[2] == 0x4E
                    && bytes[3] == 0x47
                    && bytes[4] == 0x0D
                    && bytes[5] == 0x0A
                    && bytes[6] == 0x1A
                    && bytes[7] == 0x0A) {
                return "image/png";
            }
            if (bytes.length >= 3
                    && (bytes[0] & 0xFF) == 0xFF
                    && (bytes[1] & 0xFF) == 0xD8
                    && (bytes[2] & 0xFF) == 0xFF) {
                return "image/jpeg";
            }
            if (bytes.length >= 4
                    && bytes[0] == 'G'
                    && bytes[1] == 'I'
                    && bytes[2] == 'F'
                    && bytes[3] == '8') {
                return "image/gif";
            }
            if (bytes.length >= 12
                    && bytes[0] == 'R'
                    && bytes[1] == 'I'
                    && bytes[2] == 'F'
                    && bytes[3] == 'F'
                    && bytes[8] == 'W'
                    && bytes[9] == 'E'
                    && bytes[10] == 'B'
                    && bytes[11] == 'P') {
                return "image/webp";
            }
            if (bytes.length >= 2 && bytes[0] == 'B' && bytes[1] == 'M') {
                return "image/bmp";
            }
        }
        if (StringUtils.isNotBlank(fileExt)) {
            String normalized = fileExt.strip().toLowerCase(Locale.ROOT);
            if (normalized.startsWith(".")) {
                normalized = normalized.substring(1);
            }
            return switch (normalized) {
                case "png" -> "image/png";
                case "jpg", "jpeg" -> "image/jpeg";
                case "webp" -> "image/webp";
                case "gif" -> "image/gif";
                case "bmp" -> "image/bmp";
                default -> "image/png";
            };
        }
        return "image/png";
    }

    private static boolean isStoredImageUuid(String imageUrl) {
        String lower = imageUrl.toLowerCase(Locale.ROOT);
        return !lower.startsWith("http://")
                && !lower.startsWith("https://")
                && !lower.startsWith("data:")
                && imageUrl.length() == 32;
    }

    public static void createThumbnail(String inputFile, String outputFile, int thumbWidth, int thumbHeight, int quality) throws IOException {
        File input = new File(inputFile);
        BufferedImage image = ImageIO.read(input);
        int imageWidth = image.getWidth();
        int imageHeight = image.getHeight();

        // 计算缩放比例
        double thumbRatio = (double) thumbWidth / (double) thumbHeight;
        double imageRatio = (double) imageWidth / (double) imageHeight;
        if (thumbRatio < imageRatio) {
            thumbHeight = (int) (thumbWidth / imageRatio);
        } else {
            thumbWidth = (int) (thumbHeight * imageRatio);
        }

// Create thumbnail
        // 创建缩略图
        Image thumbnail = image.getScaledInstance(thumbWidth, thumbHeight, Image.SCALE_SMOOTH);
        BufferedImage outputImage = new BufferedImage(thumbWidth, thumbHeight, BufferedImage.TYPE_INT_RGB);
        outputImage.getGraphics().drawImage(thumbnail, 0, 0, null);

// Save thumbnail
        // 保存缩略图
        File output = new File(outputFile);
        ImageIO.write(outputImage, "JPEG", output);
    }

    public static boolean isImage(String fileExt) {
        List<String> imageExtensions = Arrays.asList("jpg", "jpeg", "png", "gif", "bmp", "webp");
        return imageExtensions.contains(fileExt.toLowerCase());
    }
}
