package org.libheifjava;

/**
 * An auxiliary image of an image: depth map, HDR gain map, matte, ... (the
 * alpha channel is not listed, it is part of the decoded image).
 *
 * @param kind the kind of the auxiliary image
 * @param type the auxiliary type URN (e.g.
 * "urn:com:apple:photo:2020:aux:hdrgainmap") or "depth" for depth images
 * @param width width of the auxiliary image
 * @param height height of the auxiliary image
 * @param bitDepth bits per sample of the source
 * @param depth depth representation information (only for depth images, may
 * be null)
 *
 * @author Clemens Lanthaler
 */
public record HeifAuxiliaryInfo(Kind kind, String type, int width, int height, int bitDepth, HeifDepthInfo depth) {

    /**
     * Kind of an auxiliary image
     */
    public enum Kind {
        /** depth or disparity map (e.g. iPhone portrait mode) */
        DEPTH,
        /** HDR gain map (e.g. Apple "urn:com:apple:photo:2020:aux:hdrgainmap") */
        HDR_GAIN_MAP,
        /** segmentation matte (portrait effects, skin, hair, teeth, glasses, sky) */
        MATTE,
        /** any other auxiliary image */
        OTHER;

        static Kind of(String type) {
            String t = type == null ? "" : type.toLowerCase(java.util.Locale.ROOT);
            if (t.contains("hdrgainmap") || t.contains("gainmap")) {
                return HDR_GAIN_MAP;
            }
            if (t.contains("matte")) {
                return MATTE;
            }
            if (t.equals("depth") || t.contains("depth") || t.contains("disparity") || t.equals("urn:mpeg:hevc:2015:auxid:2")
                    || t.equals("urn:mpeg:mpegb:cicp:systems:auxiliary:depth")) {
                return DEPTH;
            }
            return OTHER;
        }
    }
}
