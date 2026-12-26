// Draws the TV banner and app icons. Run: java scripts/Art.java
import java.awt.*; import java.awt.geom.*; import java.awt.image.BufferedImage; import java.io.File; import javax.imageio.ImageIO;
public class Art {
    static void mark(Graphics2D g, double x, double y, double s) {
        Color[] c = { new Color(0xFF6A4D), new Color(0xFFB52E), new Color(0x78D8A6) };
        for (int i = 0; i < 3; i++) { double b = s * .24, l = x + i * (s - b) / 2, t = y + s * (.58 - i * .26); Path2D p = new Path2D.Double(); p.moveTo(l, t + s * .12); p.lineTo(l + b, t); p.lineTo(l + b, y + s); p.lineTo(l, y + s); p.closePath(); g.setColor(c[i]); g.fill(p); }
    }
    static Graphics2D g(BufferedImage i) { Graphics2D g = i.createGraphics(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON); g.setColor(new Color(0x0B1918)); return g; }
    public static void main(String[] a) throws Exception {
        String res = "androidApp/src/main/res/";
        BufferedImage b = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB); Graphics2D g = g(b); g.fillRect(0, 0, 640, 360); mark(g, 70, 120, 120);
        g.setFont(Font.createFont(Font.TRUETYPE_FONT, new File(res + "font/bricolage_800.ttf")).deriveFont(102f)); g.setColor(new Color(0xF5EFDF)); g.drawString("JCIPTV", 220, 218); ImageIO.write(b, "png", new File(res + "drawable-xhdpi/banner.png"));
        BufferedImage i = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB); g = g(i); g.fill(new RoundRectangle2D.Double(8, 8, 240, 240, 60, 60)); mark(g, 72, 68, 116); ImageIO.write(i, "png", new File(res + "mipmap-xxxhdpi/icon.png")); ImageIO.write(i, "png", new File("assets/icon.png"));
    }
}
