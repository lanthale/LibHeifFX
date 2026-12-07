package org.libheifjava;

/**
 * Color information of an image from the nclx box (CICP code points of ITU-T
 * H.273) and the HDR metadata.
 *
 * @param colorPrimaries e.g. 1 = BT.709/sRGB, 9 = BT.2020, 12 = Display P3
 * @param transferCharacteristics e.g. 13 = sRGB, 16 = PQ (SMPTE ST 2084), 18
 * = HLG
 * @param matrixCoefficients e.g. 0 = RGB, 1 = BT.709, 6 = BT.601, 9 = BT.2020
 * @param fullRange true if full range, false if limited (video) range
 * @param maxContentLightLevel MaxCLL in cd/m² or null
 * @param maxPicAverageLightLevel MaxFALL in cd/m² or null
 * @param masteringDisplay mastering display colour volume or null
 *
 * @author Clemens Lanthaler
 */
public record HeifColorInfo(int colorPrimaries, int transferCharacteristics, int matrixCoefficients,
        boolean fullRange, Integer maxContentLightLevel, Integer maxPicAverageLightLevel,
        MasteringDisplay masteringDisplay) {

    /** transfer characteristics: SMPTE ST 2084 (PQ) */
    public static final int TRANSFER_PQ = 16;
    /** transfer characteristics: ARIB STD-B67 (HLG) */
    public static final int TRANSFER_HLG = 18;

    /**
     * @return true for HDR transfer functions (PQ or HLG). The pixels are
     * delivered as encoded, no tone mapping to SDR is applied.
     */
    public boolean isHdr() {
        return transferCharacteristics == TRANSFER_PQ || transferCharacteristics == TRANSFER_HLG;
    }

    /**
     * Mastering display colour volume (SMPTE ST 2086).
     *
     * @param primariesX x chromaticity of the display primaries (3 values)
     * @param primariesY y chromaticity of the display primaries (3 values)
     * @param whitePointX x chromaticity of the white point
     * @param whitePointY y chromaticity of the white point
     * @param maxLuminance maximum luminance in cd/m²
     * @param minLuminance minimum luminance in cd/m²
     */
    public record MasteringDisplay(float[] primariesX, float[] primariesY, float whitePointX, float whitePointY,
            double maxLuminance, double minLuminance) {
    }
}
