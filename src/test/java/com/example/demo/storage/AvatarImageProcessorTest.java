package com.example.demo.storage;

import com.example.demo.storage.exceptions.InvalidAvatarException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AvatarImageProcessorTest {

    private SimpleMeterRegistry meterRegistry;
    private AvatarImageProcessor processor;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        AvatarStorageMetrics metrics = new AvatarStorageMetrics(meterRegistry);
        processor = new AvatarImageProcessor(metrics, 2 * 1024 * 1024L, 256);
    }

    @Test
    void centerCropsAndReEncodesTransparentPngTo256Jpeg() throws Exception {
        byte[] png = createTestImage(480, 320, BufferedImage.TYPE_INT_ARGB, "png", new Color(0, 120, 255, 128));

        byte[] jpeg = processor.sanitizeToJpeg(png);

        assertThat(jpeg).hasSizeGreaterThan(100);
        // JPEG magic bytes FF D8 FF
        assertThat(jpeg[0]).isEqualTo((byte) 0xFF);
        assertThat(jpeg[1]).isEqualTo((byte) 0xD8);
        assertThat(jpeg[2]).isEqualTo((byte) 0xFF);

        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(jpeg));
        assertThat(decoded.getWidth()).isEqualTo(256);
        assertThat(decoded.getHeight()).isEqualTo(256);
    }

    @Test
    void resizesJpegTo256Square() throws Exception {
        byte[] raw = createTestImage(600, 600, BufferedImage.TYPE_INT_RGB, "jpeg", Color.DARK_GRAY);

        byte[] out = processor.sanitizeToJpeg(raw);
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(out));

        assertThat(decoded.getWidth()).isEqualTo(256);
        assertThat(decoded.getHeight()).isEqualTo(256);
    }

    @Test
    void rejectsSpoofedNonImageBytesAndCountsRejection() {
        byte[] fake = "not a real image".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> processor.sanitizeToJpeg(fake))
                .isInstanceOf(InvalidAvatarException.class);
        assertThat(meterRegistry.get("storage.avatars.rejected").counter().count()).isEqualTo(1.0);
    }

    @Test
    void rejectsEmptyOrOversizedUploads() {
        assertThatThrownBy(() -> processor.sanitizeToJpeg(new byte[0]))
                .isInstanceOf(InvalidAvatarException.class);
        assertThatThrownBy(() -> processor.sanitizeToJpeg(null))
                .isInstanceOf(InvalidAvatarException.class);
        assertThatThrownBy(() -> processor.sanitizeToJpeg(new byte[2 * 1024 * 1024 + 1]))
                .isInstanceOf(InvalidAvatarException.class);
        assertThat(meterRegistry.get("storage.avatars.rejected").counter().count()).isEqualTo(3.0);
    }

    private static byte[] createTestImage(int w, int h, int type, String format, Color color) throws Exception {
        BufferedImage img = new BufferedImage(w, h, type);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }
}
