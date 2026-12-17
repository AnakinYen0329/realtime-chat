package com.yensf.chat.service;

import com.yensf.chat.web.ApiException;
import io.minio.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;

/**
 * Chat image uploads. Bytes are verified by magic bytes + decode, pixel-capped
 * and re-encoded (strips EXIF/GPS) before storage. Storage is S3-compatible
 * object storage (Cloudflare R2 / MinIO) when MINIO_* env is configured;
 * otherwise files land in local uploads/ and are served under /uploads/.
 * If object storage write fails, fall back to local so chat keeps working.
 */
@Service
public class ImageStorageService {
    private static final Logger log = LoggerFactory.getLogger(ImageStorageService.class);
    static final long MAX_BYTES = 10L * 1024 * 1024;
    static final long MAX_PIXELS = 40_000_000L;
    private final String endpoint, accessKey, secretKey, bucket, publicUrl;
    private final Path localDir;
    private volatile MinioClient client;

    public ImageStorageService(
            @Value("${app.storage.endpoint:${MINIO_ENDPOINT:}}") String endpoint,
            @Value("${app.storage.access-key:${MINIO_ACCESS_KEY:}}") String accessKey,
            @Value("${app.storage.secret-key:${MINIO_SECRET_KEY:}}") String secretKey,
            @Value("${app.storage.bucket:${MINIO_BUCKET:chat-images}}") String bucket,
            @Value("${app.storage.public-url:${MINIO_PUBLIC_URL:}}") String publicUrl,
            @Value("${app.storage.local-dir:uploads}") String localDir) {
        this.endpoint = endpoint; this.accessKey = accessKey; this.secretKey = secretKey;
        this.bucket = bucket; this.publicUrl = publicUrl; this.localDir = Path.of(localDir);
    }

    public boolean objectStorageConfigured() {
        return !endpoint.isBlank() && !accessKey.isBlank() && !secretKey.isBlank() && !publicUrl.isBlank();
    }

    /** Validates + re-encodes, stores, returns public URL/path for the message. */
    public String store(MultipartFile file) {
        if (file == null || file.isEmpty()) throw ApiException.badRequest("請選擇圖片");
        if (file.getSize() > MAX_BYTES) throw ApiException.badRequest("圖片不可超過 10MB");
        byte[] raw;
        try { raw = file.getBytes(); } catch (IOException e) { throw ApiException.badRequest("圖片讀取失敗"); }
        Processed p = process(raw);
        String name = UUID.randomUUID() + "." + p.ext();
        if (objectStorageConfigured()) {
            try { return putObject(name, p); }
            catch (Exception e) { log.warn("Object storage write failed, falling back to local: {}", e.getMessage()); }
        }
        return putLocal(name, p.bytes());
    }

    record Processed(byte[] bytes, String ext, String contentType) {}

    /** Magic-byte sniff + decode + re-encode. Package-visible for tests. */
    static Processed process(byte[] raw) {
        String kind = sniff(raw);
        if (kind == null) throw ApiException.badRequest("只支援 JPG、PNG、WebP 圖片");
        if (kind.equals("webp")) return new Processed(stripWebpMetadata(raw), "webp", "image/webp");
        BufferedImage img;
        try { img = ImageIO.read(new ByteArrayInputStream(raw)); }
        catch (IOException e) { img = null; }
        if (img == null) throw ApiException.badRequest("圖片內容損壞或格式不符");
        if ((long) img.getWidth() * img.getHeight() > MAX_PIXELS)
            throw ApiException.badRequest("圖片像素過大");
        boolean png = kind.equals("png");
        BufferedImage out = img;
        if (!png && img.getColorModel().hasAlpha()) { // JPEG has no alpha: flatten on white
            out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            g.setColor(Color.WHITE); g.fillRect(0, 0, out.getWidth(), out.getHeight());
            g.drawImage(img, 0, 0, null); g.dispose();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(out, png ? "png" : "jpg", bos)) throw new IOException("no writer");
        } catch (IOException e) { throw ApiException.badRequest("圖片處理失敗"); }
        return new Processed(bos.toByteArray(), png ? "png" : "jpg", png ? "image/png" : "image/jpeg");
    }

    static String sniff(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpg";
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
        return null;
    }

    /** Removes EXIF/XMP chunks from a WebP RIFF container (ImageIO cannot decode WebP). */
    static byte[] stripWebpMetadata(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(raw, 0, 12);
        int pos = 12;
        while (pos + 8 <= raw.length) {
            String id = new String(raw, pos, 4, java.nio.charset.StandardCharsets.US_ASCII);
            long size = (raw[pos + 4] & 0xFFL) | ((raw[pos + 5] & 0xFFL) << 8)
                    | ((raw[pos + 6] & 0xFFL) << 16) | ((raw[pos + 7] & 0xFFL) << 24);
            int total = (int) (8 + size + (size % 2));
            if (pos + total > raw.length) break;
            if (!id.equals("EXIF") && !id.equals("XMP ")) out.write(raw, pos, total);
            pos += total;
        }
        byte[] result = out.toByteArray();
        int riffSize = result.length - 8;
        result[4] = (byte) riffSize; result[5] = (byte) (riffSize >> 8);
        result[6] = (byte) (riffSize >> 16); result[7] = (byte) (riffSize >> 24);
        return result;
    }

    private String putLocal(String name, byte[] bytes) {
        try {
            Files.createDirectories(localDir);
            Path target = localDir.resolve(name).normalize();
            if (!target.startsWith(localDir.normalize())) throw ApiException.badRequest("檔名不合法");
            Files.write(target, bytes);
            return "/uploads/" + name;
        } catch (IOException e) { throw new IllegalStateException("圖片儲存失敗", e); }
    }

    private String putObject(String name, Processed p) throws Exception {
        MinioClient c = client();
        ensureBucket(c);
        c.putObject(PutObjectArgs.builder().bucket(bucket).object(name)
                .stream(new ByteArrayInputStream(p.bytes()), p.bytes().length, -1)
                .contentType(p.contentType()).build());
        return publicUrl.replaceAll("/+$", "") + "/" + name;
    }

    private MinioClient client() {
        if (client == null) {
            MinioClient.Builder b = MinioClient.builder().endpoint(endpoint).credentials(accessKey, secretKey);
            if (endpoint.contains("r2.cloudflarestorage.com")) b.region("auto"); // R2 requires region=auto
            client = b.build();
        }
        return client;
    }

    private void ensureBucket(MinioClient c) {
        try {
            if (!c.bucketExists(BucketExistsArgs.builder().bucket(bucket).build()))
                c.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        } catch (Exception e) { log.debug("bucket check: {}", e.getMessage()); }
        try { // public-read policy; R2 does not support PutBucketPolicy (use r2.dev), best-effort
            String policy = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\","
                    + "\"Principal\":{\"AWS\":[\"*\"]},\"Action\":[\"s3:GetObject\"],"
                    + "\"Resource\":[\"arn:aws:s3:::" + bucket + "/*\"]}]}";
            c.setBucketPolicy(SetBucketPolicyArgs.builder().bucket(bucket).config(policy).build());
        } catch (Exception e) { log.debug("bucket policy (ok on R2): {}", e.getMessage()); }
    }
}
