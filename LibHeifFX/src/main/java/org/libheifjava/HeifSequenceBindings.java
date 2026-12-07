package org.libheifjava;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.GroupLayout;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manually bound functions of libheif's sequence API (heif_sequences.h, since
 * libheif 1.20), which is not part of the jextract generated bindings
 * (org.libheif.nativ). If a function is missing (older libheif), sequences
 * are reported as not supported.
 *
 * @author Clemens Lanthaler
 */
final class HeifSequenceBindings {

    private static final Logger LOG = Logger.getLogger(HeifSequenceBindings.class.getName());
    private static volatile HeifSequenceBindings instance;
    private static volatile boolean initialized;

    private final MethodHandle hasSequence;
    private final MethodHandle getSequenceDuration;
    private final MethodHandle getSequenceTimescale;
    private final MethodHandle getTrack;
    private final MethodHandle trackRelease;
    private final MethodHandle trackHasAlpha;
    private final MethodHandle trackGetTimescale;
    private final MethodHandle trackGetRepetitions;
    private final MethodHandle trackGetResolution;
    private final MethodHandle trackDecodeNextImage;
    private final MethodHandle imageGetDuration;

    private HeifSequenceBindings(SymbolLookup lookup) {
        Linker linker = Linker.nativeLinker();
        GroupLayout error = org.libheif.nativ.heif_error.layout();
        ValueLayout ptr = ValueLayout.ADDRESS;
        ValueLayout.OfInt i32 = ValueLayout.JAVA_INT;
        hasSequence = linker.downcallHandle(lookup.findOrThrow("heif_context_has_sequence"), FunctionDescriptor.of(i32, ptr));
        getSequenceDuration = linker.downcallHandle(lookup.findOrThrow("heif_context_get_sequence_duration"), FunctionDescriptor.of(ValueLayout.JAVA_LONG, ptr));
        getSequenceTimescale = linker.downcallHandle(lookup.findOrThrow("heif_context_get_sequence_timescale"), FunctionDescriptor.of(i32, ptr));
        getTrack = linker.downcallHandle(lookup.findOrThrow("heif_context_get_track"), FunctionDescriptor.of(ptr, ptr, i32));
        trackRelease = linker.downcallHandle(lookup.findOrThrow("heif_track_release"), FunctionDescriptor.ofVoid(ptr));
        trackHasAlpha = linker.downcallHandle(lookup.findOrThrow("heif_track_has_alpha_channel"), FunctionDescriptor.of(i32, ptr));
        trackGetTimescale = linker.downcallHandle(lookup.findOrThrow("heif_track_get_timescale"), FunctionDescriptor.of(i32, ptr));
        trackGetRepetitions = linker.downcallHandle(lookup.findOrThrow("heif_track_get_number_of_repetitions"), FunctionDescriptor.of(i32, ptr));
        trackGetResolution = linker.downcallHandle(lookup.findOrThrow("heif_track_get_image_resolution"), FunctionDescriptor.of(error, ptr, ptr, ptr));
        trackDecodeNextImage = linker.downcallHandle(lookup.findOrThrow("heif_track_decode_next_image"),
                FunctionDescriptor.of(error, ptr, ptr, i32, i32, ptr));
        imageGetDuration = linker.downcallHandle(lookup.findOrThrow("heif_image_get_duration"), FunctionDescriptor.of(i32, ptr));
    }

    /**
     * @return the bindings or null if the loaded libheif has no sequence API
     */
    static HeifSequenceBindings get() {
        if (!initialized) {
            synchronized (HeifSequenceBindings.class) {
                if (!initialized) {
                    try {
                        instance = new HeifSequenceBindings(LibheifImage.symbolLookup());
                    } catch (RuntimeException ex) {
                        LOG.log(Level.INFO, "libheif has no sequence API (libheif < 1.20?): {0}", ex.getMessage());
                    }
                    initialized = true;
                }
            }
        }
        return instance;
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException r) {
            return r;
        }
        if (t instanceof Error e) {
            throw e;
        }
        return new IllegalStateException(t);
    }

    boolean hasSequence(MemorySegment ctx) {
        try {
            return (int) hasSequence.invokeExact(ctx) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    long sequenceDuration(MemorySegment ctx) {
        try {
            return (long) getSequenceDuration.invokeExact(ctx);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    long sequenceTimescale(MemorySegment ctx) {
        try {
            return Integer.toUnsignedLong((int) getSequenceTimescale.invokeExact(ctx));
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** @param id track ID or 0 for the first visual track; NULL if none */
    MemorySegment track(MemorySegment ctx, int id) {
        try {
            return (MemorySegment) getTrack.invokeExact(ctx, id);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    void release(MemorySegment track) {
        try {
            trackRelease.invokeExact(track);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    boolean hasAlpha(MemorySegment track) {
        try {
            return (int) trackHasAlpha.invokeExact(track) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    long timescale(MemorySegment track) {
        try {
            return Integer.toUnsignedLong((int) trackGetTimescale.invokeExact(track));
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    int repetitions(MemorySegment track) {
        try {
            return (int) trackGetRepetitions.invokeExact(track);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** @return the heif_error struct */
    MemorySegment resolution(SegmentAllocator allocator, MemorySegment track, MemorySegment outWidth, MemorySegment outHeight) {
        try {
            return (MemorySegment) trackGetResolution.invokeExact(allocator, track, outWidth, outHeight);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** @return the heif_error struct (code heif_error_End_of_sequence after the last frame) */
    MemorySegment decodeNextImage(SegmentAllocator allocator, MemorySegment track, MemorySegment outImage, int colorspace, int chroma, MemorySegment options) {
        try {
            return (MemorySegment) trackDecodeNextImage.invokeExact(allocator, track, outImage, colorspace, chroma, options);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** @return display duration of a decoded frame in track clock ticks */
    long duration(MemorySegment image) {
        try {
            return Integer.toUnsignedLong((int) imageGetDuration.invokeExact(image));
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }
}
