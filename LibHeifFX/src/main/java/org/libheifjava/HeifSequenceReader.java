package org.libheifjava;

import java.io.IOException;
import java.lang.foreign.MemorySegment;

/**
 * Reads the frames of an image sequence (animated AVIF, HEIF image sequence)
 * one after another; opened with {@link HeifFile#openSequence()}:
 * <pre>{@code
 * try (HeifFile heif = HeifFile.open(path); HeifSequenceReader frames = heif.openSequence()) {
 *     DecodedImage<int[]> frame;
 *     while ((frame = frames.nextArgb()) != null) {
 *         show(frame.pixels(), frame.durationMillis());
 *     }
 * }
 * }</pre>
 * After {@link LibheifImage#getMaxSequenceFrames()} frames the reader
 * stops (protection against huge or endless videos). The settings and the
 * decoding listener of the {@link HeifFile} apply. Synchronized on the
 * HeifFile.
 *
 * @author Clemens Lanthaler
 */
public final class HeifSequenceReader implements AutoCloseable {

    private final HeifFile file;
    private final HeifSession session;
    private final MemorySegment track;
    private int frameIndex;
    private boolean finished;
    private boolean closed;

    HeifSequenceReader(HeifFile file, HeifSession session, MemorySegment track) {
        this.file = file;
        this.session = session;
        this.track = track;
    }

    /**
     * @return index of the frame the next call returns (= number of frames
     * read so far)
     */
    public int getFrameIndex() {
        synchronized (file) {
            return frameIndex;
        }
    }

    /**
     * @return the next frame as ARGB ints (0xAARRGGBB) or null after the last
     * frame
     * @throws IOException if the frame cannot be decoded
     */
    @SuppressWarnings("unchecked")
    public DecodedImage<int[]> nextArgb() throws IOException {
        return (DecodedImage<int[]>) next(HeifSession.PixelFormat.ARGB);
    }

    /**
     * @return the next frame as R, G, B[, A] bytes (see
     * {@link DecodedImage#alpha()}) or null after the last frame
     * @throws IOException if the frame cannot be decoded
     */
    @SuppressWarnings("unchecked")
    public DecodedImage<byte[]> nextBytes() throws IOException {
        return (DecodedImage<byte[]>) next(HeifSession.PixelFormat.RGB_OR_RGBA);
    }

    /**
     * @return the next frame as unsigned 16 bit R, G, B[, A] samples or null
     * after the last frame
     * @throws IOException if the frame cannot be decoded
     */
    @SuppressWarnings("unchecked")
    public DecodedImage<short[]> next16() throws IOException {
        return (DecodedImage<short[]>) next(HeifSession.PixelFormat.RGB16_OR_RGBA16);
    }

    private DecodedImage<?> next(HeifSession.PixelFormat format) throws IOException {
        synchronized (file) {
            if (closed) {
                throw new IllegalStateException("HeifSequenceReader already closed");
            }
            if (finished) {
                return null;
            }
            if (frameIndex >= LibheifImage.getMaxSequenceFrames()) {
                finished = true;
                return null;
            }
            DecodedImage<?> frame = session.decodeNextFrame(track, format, file.decodingListener());
            if (frame == null) {
                finished = true;
            } else {
                frameIndex++;
            }
            return frame;
        }
    }

    /**
     * Releases the track (also done when the HeifFile is closed).
     */
    @Override
    public void close() {
        synchronized (file) {
            if (!closed) {
                closed = true;
                session.releaseTrack(track);
            }
        }
    }
}
