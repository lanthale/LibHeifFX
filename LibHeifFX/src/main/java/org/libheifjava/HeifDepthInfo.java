package org.libheifjava;

/**
 * Depth representation information of a depth image (from the HEVC depth
 * representation SEI). Values that are not present are null.
 *
 * @param type 0 = uniform inverse Z, 1 = uniform disparity, 2 = uniform Z, 3 =
 * nonuniform disparity
 * @param zNear nearest depth or null
 * @param zFar farthest depth or null
 * @param dMin minimum disparity or null
 * @param dMax maximum disparity or null
 *
 * @author Clemens Lanthaler
 */
public record HeifDepthInfo(int type, Double zNear, Double zFar, Double dMin, Double dMax) {
}
