package org.libheifjava;

/**
 * Information about the image sequence (animation/video track) of a file.
 * The number of frames is not stored in the file; it is known only after all
 * frames are decoded.
 *
 * @param width width of the frames
 * @param height height of the frames
 * @param hasAlpha true if the frames have an alpha channel
 * @param durationMillis total duration of the sequence as stored in the file
 * (including all playbacks) in milliseconds, 0 if unknown or endless; the
 * duration of each frame is {@link DecodedImage#durationMillis()}
 * @param loopCount number of playbacks, 0 = endless (the frames are returned
 * only once by {@link HeifSequenceReader}, repeating is up to the caller)
 *
 * @author Clemens Lanthaler
 */
public record HeifSequenceInfo(int width, int height, boolean hasAlpha, long durationMillis, int loopCount) {
}
