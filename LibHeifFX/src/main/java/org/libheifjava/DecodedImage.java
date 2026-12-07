package org.libheifjava;

/**
 * A decoded image, thumbnail, auxiliary image or sequence frame; rows without
 * padding.
 *
 * @param <T> the pixel array:
 * <ul>
 * <li>{@code int[]}: one 0xAARRGGBB value per pixel</li>
 * <li>{@code byte[]}: {@link #channels()} unsigned 8 bit samples per pixel
 * (R, G, B[, A] or gray)</li>
 * <li>{@code short[]}: {@link #channels()} unsigned 16 bit samples per pixel
 * (R, G, B[, A] or gray), use {@code value & 0xFFFF}</li>
 * </ul>
 * @param info information of the image (for a thumbnail or auxiliary image:
 * of the image it belongs to; null for sequence frames)
 * @param width width of the pixel data
 * @param height height of the pixel data
 * @param channels samples per pixel: 1 (gray, auxiliary images), 3 (RGB) or 4
 * (RGBA; always 4 for {@code int[]})
 * @param bitsPerChannel 8 or 16 (values scaled to the full 16 bit range)
 * @param thumbnail true if the pixels are those of a thumbnail
 * @param durationMillis display duration of a sequence frame, 0 for still
 * images
 * @param pixels the pixels (color images: sRGB unless the conversion is
 * disabled with {@link LibheifImage#setConvertToSrgb(boolean)}; never
 * premultiplied)
 *
 * @author Clemens Lanthaler
 */
public record DecodedImage<T>(HeifImageInfo info, int width, int height, int channels, int bitsPerChannel,
        boolean thumbnail, int durationMillis, T pixels) {

    /**
     * @return true if the pixel data contains an alpha channel
     */
    public boolean alpha() {
        return channels == 4;
    }

    /**
     * @return bytes per pixel of the pixel data (e.g. 3 for RGB bytes, 8 for
     * RGBA shorts, 4 for ARGB ints)
     */
    public int bytesPerPixel() {
        return channels * bitsPerChannel / 8;
    }
}
