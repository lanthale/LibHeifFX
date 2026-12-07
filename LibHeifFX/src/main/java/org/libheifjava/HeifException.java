package org.libheifjava;

import java.io.IOException;

/**
 * Error reported by libheif (struct heif_error). Carries the libheif error
 * code and sub code, so callers can distinguish e.g. an unsupported codec from
 * a broken file.
 *
 * @author Clemens Lanthaler
 */
public class HeifException extends IOException {

    private static final long serialVersionUID = 1L;

    // enum heif_error_code (stable libheif ABI)
    public static final int INPUT_DOES_NOT_EXIST = 1;
    public static final int INVALID_INPUT = 2;
    public static final int UNSUPPORTED_FILETYPE = 3;
    public static final int UNSUPPORTED_FEATURE = 4;
    public static final int USAGE_ERROR = 5;
    public static final int MEMORY_ALLOCATION_ERROR = 6;
    public static final int DECODER_PLUGIN_ERROR = 7;
    public static final int PLUGIN_LOADING_ERROR = 11;
    public static final int CANCELED = 12;

    /** enum heif_suberror_code: heif_suberror_Security_limit_exceeded */
    public static final int SUBERROR_SECURITY_LIMIT_EXCEEDED = 1000;

    private final int errorCode;
    private final int subCode;
    private final String libheifMessage;

    public HeifException(String context, int errorCode, int subCode, String libheifMessage) {
        super(context + " (libheif error " + errorCode + "/" + subCode
                + (libheifMessage == null || libheifMessage.isEmpty() ? "" : ": " + libheifMessage) + ")");
        this.errorCode = errorCode;
        this.subCode = subCode;
        this.libheifMessage = libheifMessage;
    }

    /** @return libheif heif_error_code */
    public int getErrorCode() {
        return errorCode;
    }

    /** @return libheif heif_suberror_code */
    public int getSubCode() {
        return subCode;
    }

    /** @return the message text of libheif (may be empty) */
    public String getLibheifMessage() {
        return libheifMessage;
    }

    /**
     * @return true if the file is valid but uses a format, codec or feature
     * the bundled libheif cannot decode (e.g. missing codec plugin)
     */
    public boolean isUnsupported() {
        return errorCode == UNSUPPORTED_FILETYPE || errorCode == UNSUPPORTED_FEATURE
                || errorCode == PLUGIN_LOADING_ERROR;
    }

    /** @return true if the file is broken, truncated or no HEIF/AVIF file */
    public boolean isInvalidInput() {
        return errorCode == INVALID_INPUT || errorCode == INPUT_DOES_NOT_EXIST;
    }

    /**
     * @return true if the image exceeds a security limit (e.g. the maximum
     * number of pixels, see {@link LibheifImage#setMaxImagePixels(long)})
     */
    public boolean isSecurityLimitExceeded() {
        return subCode == SUBERROR_SECURITY_LIMIT_EXCEEDED;
    }
}
