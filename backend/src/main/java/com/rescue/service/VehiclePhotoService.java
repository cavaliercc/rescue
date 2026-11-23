package com.rescue.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * 车辆证照的**占位图**生成器。
 *
 * `vehicle/manage/add|modify` 是 multipart，必须真的带上行驶证 / 保单文件，但这套页面是造数工具，
 * 手里没有真实证照。这里按槽位画一张带车牌和槽位名的 PNG，一眼能看出是测试数据，不会和真实证照混淆。
 *
 * 注意：容器里的 JRE 可能没有中文字体，中文会画成方框——不影响上传，只影响图上文字好不好看。
 */
@Slf4j
@Service
public class VehiclePhotoService {

    private static final int WIDTH = 640;
    private static final int HEIGHT = 440;

    /** 按槽位取一个固定色相，六个槽位颜色各不相同，便于在平台上分辨 */
    private static Color tint(int slot) {
        return Color.getHSBColor(((slot * 47 + 205) % 360) / 360f, 0.55f, 0.72f);
    }

    /**
     * @param label 槽位名，如「行驶证正本」
     * @param plate 车牌号，画在图上便于对应车辆
     * @param slot  槽位序号，决定底色
     */
    public byte[] placeholderPng(String label, String plate, int slot) throws IOException {
        BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            Color base = tint(slot);
            g.setPaint(new GradientPaint(0, 0, base, WIDTH, HEIGHT, base.darker()));
            g.fillRect(0, 0, WIDTH, HEIGHT);

            g.setColor(new Color(255, 255, 255, 60));
            g.setStroke(new BasicStroke(2f));
            g.drawRect(24, 24, WIDTH - 48, HEIGHT - 48);

            g.setColor(Color.WHITE);
            drawCentered(g, label, new Font(Font.SANS_SERIF, Font.BOLD, 46), 200);
            drawCentered(g, plate, new Font(Font.SANS_SERIF, Font.PLAIN, 28), 256);
            g.setColor(new Color(255, 255, 255, 180));
            drawCentered(g, "PLACEHOLDER - TEST DATA", new Font(Font.SANS_SERIF, Font.PLAIN, 18), 384);
        } finally {
            g.dispose();
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private void drawCentered(Graphics2D g, String text, Font font, int baseline) {
        if (text == null || text.isBlank()) return;
        g.setFont(font);
        int w = g.getFontMetrics().stringWidth(text);
        g.drawString(text, (WIDTH - w) / 2, baseline);
    }
}
