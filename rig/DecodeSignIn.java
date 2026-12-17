import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import javax.imageio.ImageIO;

// Run in source-file mode with the app jar. Keep the screen and code in memory.
class DecodeSignIn {
    public static void main(String[] args) throws Exception {
        var image = ImageIO.read(System.in);
        int width = image.getWidth(), height = image.getHeight();
        var rgb = new RGBLuminanceSource(width, height, image.getRGB(0, 0, width, height, null, 0, width));
        var bitmap = new BinaryBitmap(new HybridBinarizer(rgb));
        System.out.print(new QRCodeReader().decode(bitmap).getText());
    }
}
