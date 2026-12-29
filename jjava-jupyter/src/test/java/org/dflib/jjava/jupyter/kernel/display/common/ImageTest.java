package org.dflib.jjava.jupyter.kernel.display.common;

import org.dflib.jjava.jupyter.kernel.display.DisplayData;
import org.dflib.jjava.jupyter.kernel.display.Renderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

public class ImageTest {

    private Renderer renderer;

    @BeforeEach
    public void setUp() {
        this.renderer = new Renderer();
        Image.registerAll(this.renderer);
    }

    // base64 works on 3 bytes at a time, so try files with 0, 1 and 2 bytes left over
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12})
    public void rendersWholeImage(int width) throws IOException {
        BufferedImage image = new BufferedImage(width, 10, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) {
            image.setRGB(x, x % 10, 0x123456 * (x + 1));
        }
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        ImageIO.write(image, "png", expected);

        DisplayData data = renderer.render(image);

        byte[] actual = Base64.getDecoder().decode((String) data.getData(Image.PNG));
        assertArrayEquals(expected.toByteArray(), actual);
    }
}
