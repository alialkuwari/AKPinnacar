import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Decode first QR found in a PNG. Usage: java -cp "...;core.jar" DecodeQr shot.png */
public class DecodeQr {
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: DecodeQr <png>");
            System.exit(2);
        }
        BufferedImage img = ImageIO.read(new File(args[0]));
        int w = img.getWidth();
        int h = img.getHeight();
        int[] pixels = img.getRGB(0, 0, w, h, null, 0, w);
        BinaryBitmap bitmap = new BinaryBitmap(
            new HybridBinarizer(new RGBLuminanceSource(w, h, pixels)));
        Result result = new MultiFormatReader().decode(bitmap);
        System.out.println(result.getText());
    }
}
