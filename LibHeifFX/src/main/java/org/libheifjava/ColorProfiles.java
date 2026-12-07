package org.libheifjava;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.ColorConvertOp;
import java.awt.image.ColorModel;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.nio.ByteBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Converts decoded pixels from an embedded ICC profile (e.g. Display P3) to
 * sRGB with the color management of Java2D (LittleCMS).
 */
final class ColorProfiles {

    private static final Logger LOG = Logger.getLogger(ColorProfiles.class.getName());
    private static final ICC_Profile SRGB = ICC_Profile.getInstance(ColorSpace.CS_sRGB);
    /** tolerance for the colorants (s15Fixed16) to treat a profile as sRGB */
    private static final double COLORANT_TOLERANCE = 0.002;

    private ColorProfiles() {
    }

    /**
     * @return the parsed RGB profile or null if it is missing, invalid, not
     * RGB or (practically) sRGB, i.e. no conversion is needed
     */
    static ICC_Profile profileToConvert(byte[] icc) {
        if (icc == null || icc.length == 0) {
            return null;
        }
        try {
            ICC_Profile profile = ICC_Profile.getInstance(icc);
            if (profile.getColorSpaceType() != ColorSpace.TYPE_RGB) {
                LOG.log(Level.FINE, "Ignoring non RGB ICC profile (type {0})", profile.getColorSpaceType());
                return null;
            }
            return isSrgb(profile) ? null : profile;
        } catch (IllegalArgumentException ex) {
            LOG.log(Level.FINE, "Ignoring invalid ICC profile", ex);
            return null;
        }
    }

    /**
     * Compares the red/green/blue colorants (rXYZ, gXYZ, bXYZ) with those of
     * sRGB. Matrix/TRC profiles with the sRGB primaries are treated as sRGB.
     */
    static boolean isSrgb(ICC_Profile profile) {
        int[] tags = {ICC_Profile.icSigRedColorantTag, ICC_Profile.icSigGreenColorantTag, ICC_Profile.icSigBlueColorantTag};
        for (int tag : tags) {
            byte[] a = profile.getData(tag);
            byte[] b = SRGB.getData(tag);
            if (a == null || b == null || a.length < 20 || b.length < 20) {
                return false; // e.g. LUT based profile
            }
            ByteBuffer ba = ByteBuffer.wrap(a);
            ByteBuffer bb = ByteBuffer.wrap(b);
            for (int i = 8; i < 20; i += 4) {
                if (Math.abs(ba.getInt(i) - bb.getInt(i)) / 65536.0 > COLORANT_TOLERANCE) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Converts interleaved R, G, B[, A] bytes from the given profile to sRGB;
     * the alpha channel is kept.
     *
     * @return the converted pixels (a new array)
     */
    static byte[] toSrgb(byte[] pixels, int width, int height, boolean alpha, ICC_Profile profile) {
        int channels = alpha ? 4 : 3;
        int[] offsets = alpha ? new int[]{0, 1, 2, 3} : new int[]{0, 1, 2};
        byte[] out = new byte[pixels.length];
        BufferedImage src = image(pixels, width, height, channels, offsets, new ICC_ColorSpace(profile), alpha);
        BufferedImage dst = image(out, width, height, channels, offsets, ColorSpace.getInstance(ColorSpace.CS_sRGB), alpha);
        new ColorConvertOp(null).filter(src, dst);
        return out;
    }

    /**
     * Converts interleaved R, G, B[, A] unsigned 16 bit samples from the given
     * profile to sRGB; the alpha channel is kept.
     *
     * @return the converted pixels (a new array)
     */
    static short[] toSrgb16(short[] pixels, int width, int height, boolean alpha, ICC_Profile profile) {
        int channels = alpha ? 4 : 3;
        int[] offsets = alpha ? new int[]{0, 1, 2, 3} : new int[]{0, 1, 2};
        short[] out = new short[pixels.length];
        BufferedImage src = image16(pixels, width, height, channels, offsets, new ICC_ColorSpace(profile), alpha);
        BufferedImage dst = image16(out, width, height, channels, offsets, ColorSpace.getInstance(ColorSpace.CS_sRGB), alpha);
        new ColorConvertOp(null).filter(src, dst);
        return out;
    }

    private static BufferedImage image16(short[] data, int width, int height, int channels, int[] offsets, ColorSpace cs, boolean alpha) {
        ColorModel cm = new ComponentColorModel(cs, alpha, false,
                alpha ? ColorModel.TRANSLUCENT : ColorModel.OPAQUE, DataBuffer.TYPE_USHORT);
        WritableRaster raster = Raster.createInterleavedRaster(new DataBufferUShort(data, data.length),
                width, height, width * channels, channels, offsets, null);
        return new BufferedImage(cm, raster, false, null);
    }

    private static BufferedImage image(byte[] data, int width, int height, int channels, int[] offsets, ColorSpace cs, boolean alpha) {
        ColorModel cm = new ComponentColorModel(cs, alpha, false,
                alpha ? ColorModel.TRANSLUCENT : ColorModel.OPAQUE, DataBuffer.TYPE_BYTE);
        WritableRaster raster = Raster.createInterleavedRaster(new DataBufferByte(data, data.length),
                width, height, width * channels, channels, offsets, null);
        return new BufferedImage(cm, raster, false, null);
    }
}
