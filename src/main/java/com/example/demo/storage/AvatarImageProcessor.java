package com.example.demo.storage;

import com.example.demo.storage.exceptions.InvalidAvatarException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * Pure JDK image validator and sanitizer for user avatars.
 * Verifies real image bytes, protects against oversized/malformed uploads, center-crops
 * to a square, flattens transparency onto white, and re-encodes as JPEG so all EXIF/GPS
 * metadata and trailing payloads are stripped before storage.
 */
@Component
public class AvatarImageProcessor {

    private static final int MAX_SOURCE_DIMENSION = 10_000;
    private static final float JPEG_QUALITY = 0.88f;

    private final AvatarStorageMetrics metrics;
    private final long maxSizeBytes;
    private final int dimensionPx;

    @Autowired
    public AvatarImageProcessor(
            AvatarStorageMetrics metrics,
            @Value("${app.storage.avatars.max-size-bytes:2097152}") long maxSizeBytes,
            @Value("${app.storage.avatars.dimension-px:256}") int dimensionPx) {
        this.metrics = metrics;
        this.maxSizeBytes = Math.max(maxSizeBytes, 1L);
        this.dimensionPx = Math.max(dimensionPx, 32);
    }

    public byte[] sanitizeToJpeg(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            metrics.recordRejected();
            throw new InvalidAvatarException("Avatar image file is required");
        }
        if (rawBytes.length > maxSizeBytes) {
            metrics.recordRejected();
            throw new InvalidAvatarException("Avatar image exceeds maximum allowed size of "
                    + (maxSizeBytes / (1024 * 1024)) + " MB");
        }

        BufferedImage source = decodeImage(rawBytes);
        BufferedImage square = cropAndScaleToSquare(source, dimensionPx);
        return encodeJpeg(square);
    }

    private BufferedImage decodeImage(byte[] rawBytes) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(rawBytes));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                metrics.recordRejected();
                throw new InvalidAvatarException("Uploaded file is not a supported image (JPEG, PNG, GIF, BMP)");
            }
            if (image.getWidth() > MAX_SOURCE_DIMENSION || image.getHeight() > MAX_SOURCE_DIMENSION) {
                metrics.recordRejected();
                throw new InvalidAvatarException("Avatar image dimensions exceed the maximum allowed limit");
            }
            return image;
        } catch (IOException ex) {
            metrics.recordRejected();
            throw new InvalidAvatarException("Could not decode uploaded image file");
        }
    }

    private static BufferedImage cropAndScaleToSquare(BufferedImage source, int targetSize) {
        int width = source.getWidth();
        int height = source.getHeight();
        int minSide = Math.min(width, height);
        int sx = (width - minSide) / 2;
        int sy = (height - minSide) / 2;

        BufferedImage dest = new BufferedImage(targetSize, targetSize, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dest.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, targetSize, targetSize);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, targetSize, targetSize, sx, sy, sx + minSide, sy + minSide, null);
        } finally {
            g.dispose();
        }
        return dest;
    }

    private static byte[] encodeJpeg(BufferedImage image) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IllegalStateException("No JPEG ImageWriter available in this JVM");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream out = new ByteArrayOutputStream(16_384);
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
            }
            writer.write(null, new IIOImage(image, null, null), param);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to re-encode avatar image as JPEG", ex);
        } finally {
            writer.dispose();
        }
    }
}
