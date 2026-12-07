package org.libheifjava;

/**
 * A decoded image, rows without padding.
 *
 * @param <T> byte[] (R, G, B[, A] per pixel) or int[] (0xAARRGGBB per pixel)
 * @param info information of the requested image (for a thumbnail: of the
 * image the thumbnail belongs to)
 * @param width width of the pixel data
 * @param height height of the pixel data
 * @param alpha for byte[]: true = R, G, B, A (4 bytes per pixel), false =
 * R, G, B (3 bytes per pixel); for int[] always true
 * @param thumbnail true if the pixels are those of a thumbnail
 * @param pixels the pixels (sRGB, unless the conversion is disabled with
 * {@link LibheifImage#setConvertToSrgb(boolean)}; never premultiplied)
 *
 * @author Clemens Lanthaler
 */
public record DecodedImage<T>(HeifImageInfo info, int width, int height, boolean alpha,
        boolean thumbnail, T pixels) {

    /**
     * @return bytes per pixel of a byte[] (3 or 4)
     */
    public int bytesPerPixel() {
        return alpha ? 4 : 3;
    }
}
