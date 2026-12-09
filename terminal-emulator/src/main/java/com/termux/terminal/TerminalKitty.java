package com.termux.terminal;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * The <a href="https://sw.kovidgoyal.net/kitty/graphics-protocol/">Kitty graphics protocol</a>.
 *
 * Images are received with an APC command in the form `ESC _ G <control data> ; <payload> ESC \`.
 * The decoded image is stored by the terminal and placed on the screen as a
 * {@link TerminalBitmap}, so it scrolls and is selected with the terminal text.
 *
 * Direct transmission (`t=d`), regular file transmission (`t=f`), temporary file transmission
 * (`t=t`) and shared memory transmission (`t=s`) are supported. File and shared memory names are
 * base64 encoded as required by the protocol. Files in sensitive directories are refused, and
 * temporary files are only deleted when they are inside a known temporary directory.
 * PNG, RGB, RGBA and indexed color images are supported, including zlib compression (`o=z`).
 * Indexed color images use a snapshot of the palette at decode time.
 *
 * Unicode placeholders (`U=1`) are supported: a virtual placement is registered and the image is
 * drawn in the cells that contain the placeholder character, using the diacritics that follow it.
 * Animations, compositions and relative placements are not supported. The z-index is recorded for
 * delete commands but does not change the draw order, because images are drawn as terminal cells.
 * A feature query for an unsupported action omits the `e` key from the reply, which lets clients
 * fall back to normal placement.
 */
public final class TerminalKitty {

    public static final String LOG_TAG = "TerminalKitty";

    /** Max base64 payload held while waiting for the remaining image chunks. */
    private static final int MAX_PENDING_PAYLOAD = 8 * 1024 * 1024;

    /** Max decoded image bytes kept for later `a=p` placement. */
    private static final long MAX_STORED_BYTES = 64L * 1024 * 1024;

    /** Max number of images kept for later `a=p` placement. */
    private static final int MAX_STORED_IMAGES = 128;

    /** Max number of placements tracked for delete commands. */
    private static final int MAX_PLACEMENTS = 256;

    /** Max memory used by bitmaps created for virtual placements. */
    private static final long MAX_VIRTUAL_BITMAP_BYTES = 64L * 1024 * 1024;

    /**
     * Directories searched for POSIX shared memory objects sent with `t=s`. Termux clients store
     * shared memory objects in their temporary directory, which is shared by the terminal app.
     */
    private static final String[] SHARED_MEMORY_DIRS = {
        "/dev/shm",
        "/data/data/com.termux/files/usr/tmp",
        "/data/data/com.termux/files/usr/glibc/tmp",
        "/tmp",
        "/data/local/tmp"
    };

    /** Max number of pixels decoded for a single image. */
    private static final int MAX_IMAGE_PIXELS = TerminalBitmap.MAX_BITMAP_SIZE / 4;

    /**
     * Max bitmap width and height supported by {@link Canvas}. This matches
     * `Canvas.MAXIMUM_BITMAP_SIZE`, which Skia hardcodes to 32766.
     */
    private static final int MAX_BITMAP_DIMENSION = 32766;

    /** The Unicode placeholder character used for virtual image placements. */
    public static final int PLACEHOLDER_CODE_POINT = 0x10EEEE;

    /**
     * Diacritics that encode the row, column and most significant image id byte of a placeholder
     * cell, in the order defined by the protocol.
     */
    private static final int[] DIACRITICS = {
        0x0305, 0x030d, 0x030e, 0x0310, 0x0312, 0x033d, 0x033e, 0x033f, 0x0346, 0x034a,
        0x034b, 0x034c, 0x0350, 0x0351, 0x0352, 0x0357, 0x035b, 0x0363, 0x0364, 0x0365,
        0x0366, 0x0367, 0x0368, 0x0369, 0x036a, 0x036b, 0x036c, 0x036d, 0x036e, 0x036f,
        0x0483, 0x0484, 0x0485, 0x0486, 0x0487, 0x0592, 0x0593, 0x0594, 0x0595, 0x0597,
        0x0598, 0x0599, 0x059c, 0x059d, 0x059e, 0x059f, 0x05a0, 0x05a1, 0x05a8, 0x05a9,
        0x05ab, 0x05ac, 0x05af, 0x05c4, 0x0610, 0x0611, 0x0612, 0x0613, 0x0614, 0x0615,
        0x0616, 0x0617, 0x0657, 0x0658, 0x0659, 0x065a, 0x065b, 0x065d, 0x065e, 0x06d6,
        0x06d7, 0x06d8, 0x06d9, 0x06da, 0x06db, 0x06dc, 0x06df, 0x06e0, 0x06e1, 0x06e2,
        0x06e4, 0x06e7, 0x06e8, 0x06eb, 0x06ec, 0x0730, 0x0732, 0x0733, 0x0735, 0x0736,
        0x073a, 0x073d, 0x073f, 0x0740, 0x0741, 0x0743, 0x0745, 0x0747, 0x0749, 0x074a,
        0x07eb, 0x07ec, 0x07ed, 0x07ee, 0x07ef, 0x07f0, 0x07f1, 0x07f3, 0x0816, 0x0817,
        0x0818, 0x0819, 0x081b, 0x081c, 0x081d, 0x081e, 0x081f, 0x0820, 0x0821, 0x0822,
        0x0823, 0x0825, 0x0826, 0x0827, 0x0829, 0x082a, 0x082b, 0x082c, 0x082d, 0x0951,
        0x0953, 0x0954, 0x0f82, 0x0f83, 0x0f86, 0x0f87, 0x135d, 0x135e, 0x135f, 0x17dd,
        0x193a, 0x1a17, 0x1a75, 0x1a76, 0x1a77, 0x1a78, 0x1a79, 0x1a7a, 0x1a7b, 0x1a7c,
        0x1b6b, 0x1b6d, 0x1b6e, 0x1b6f, 0x1b70, 0x1b71, 0x1b72, 0x1b73, 0x1cd0, 0x1cd1,
        0x1cd2, 0x1cda, 0x1cdb, 0x1ce0, 0x1dc0, 0x1dc1, 0x1dc3, 0x1dc4, 0x1dc5, 0x1dc6,
        0x1dc7, 0x1dc8, 0x1dc9, 0x1dcb, 0x1dcc, 0x1dd1, 0x1dd2, 0x1dd3, 0x1dd4, 0x1dd5,
        0x1dd6, 0x1dd7, 0x1dd8, 0x1dd9, 0x1dda, 0x1ddb, 0x1ddc, 0x1ddd, 0x1dde, 0x1ddf,
        0x1de0, 0x1de1, 0x1de2, 0x1de3, 0x1de4, 0x1de5, 0x1de6, 0x1dfe, 0x20d0, 0x20d1,
        0x20d4, 0x20d5, 0x20d6, 0x20d7, 0x20db, 0x20dc, 0x20e1, 0x20e7, 0x20e9, 0x20f0,
        0x2cef, 0x2cf0, 0x2cf1, 0x2de0, 0x2de1, 0x2de2, 0x2de3, 0x2de4, 0x2de5, 0x2de6,
        0x2de7, 0x2de8, 0x2de9, 0x2dea, 0x2deb, 0x2dec, 0x2ded, 0x2dee, 0x2def, 0x2df0,
        0x2df1, 0x2df2, 0x2df3, 0x2df4, 0x2df5, 0x2df6, 0x2df7, 0x2df8, 0x2df9, 0x2dfa,
        0x2dfb, 0x2dfc, 0x2dfd, 0x2dfe, 0x2dff, 0xa66f, 0xa67c, 0xa67d, 0xa6f0, 0xa6f1,
        0xa8e0, 0xa8e1, 0xa8e2, 0xa8e3, 0xa8e4, 0xa8e5, 0xa8e6, 0xa8e7, 0xa8e8, 0xa8e9,
        0xa8ea, 0xa8eb, 0xa8ec, 0xa8ed, 0xa8ee, 0xa8ef, 0xa8f0, 0xa8f1, 0xaab0, 0xaab2,
        0xaab3, 0xaab7, 0xaab8, 0xaabe, 0xaabf, 0xaac1, 0xfe20, 0xfe21, 0xfe22, 0xfe23,
        0xfe24, 0xfe25, 0xfe26, 0x10a0f, 0x10a38, 0x1d185, 0x1d186, 0x1d187, 0x1d188, 0x1d189,
        0x1d1aa, 0x1d1ab, 0x1d1ac, 0x1d1ad, 0x1d242, 0x1d243, 0x1d244,
    };

    /** Maps a diacritic code point to its index in {@link #DIACRITICS}. */
    private static final HashMap<Integer, Integer> DIACRITIC_INDICES = buildDiacriticIndices();

    private static final char ACTION_TRANSMIT = 't';
    private static final char ACTION_TRANSMIT_AND_DISPLAY = 'T';
    private static final char ACTION_PUT = 'p';
    private static final char ACTION_DELETE = 'd';
    private static final char ACTION_QUERY = 'q';



    private static final class StoredImage {
        final Bitmap bitmap;
        final long sizeBytes;

        StoredImage(Bitmap bitmap) {
            this.bitmap = bitmap;
            this.sizeBytes = bitmap.getAllocationByteCount();
        }
    }

    private static final class Placement {
        final TerminalBuffer buffer;
        final long imageId;
        final long placementId;
        final int bitmapNum;
        final int left;
        final int top;
        final int columns;
        final int rows;
        final long zIndex;
        /** True for a virtual placement that is displayed by Unicode placeholder cells. */
        boolean virtual;
        /** Memory used by the bitmap of a virtual placement. */
        long bitmapBytes;

        Placement(TerminalBuffer buffer, long imageId, long placementId, int bitmapNum,
                  int left, int top, int columns, int rows, long zIndex) {
            this.buffer = buffer;
            this.imageId = imageId;
            this.placementId = placementId;
            this.bitmapNum = bitmapNum;
            this.left = left;
            this.top = top;
            this.columns = columns;
            this.rows = rows;
            this.zIndex = zIndex;
        }
    }



    private final TerminalSessionClient mClient;
    private final TerminalEmulator mEmulator;

    private final LinkedHashMap<Long, StoredImage> mImages = new LinkedHashMap<>(16, 0.75f, true);
    private final ArrayList<Placement> mPlacements = new ArrayList<>();
    private final HashMap<Long, Long> mImageNumbers = new HashMap<>();
    private long mStoredBytes;
    private long mVirtualBitmapBytes;
    private long mNextImageId = 1;

    private boolean mPending;
    private StringBuilder mPayload = new StringBuilder();
    private String mDecodeErrorMessage = "EINVAL:failed to decode image";

    private char mAction;
    private int mFormat;
    private char mTransmission;
    private char mCompression;
    private long mWidth;
    private long mHeight;
    private long mImageId;
    private long mImageNumber;
    private long mPlacementId;
    private long mSourceX;
    private long mSourceY;
    private long mSourceWidth;
    private long mSourceHeight;
    private long mOffsetX;
    private long mOffsetY;
    private long mColumns;
    private long mRows;
    private long mZIndex;
    private long mDataSize;
    private long mDataOffset;
    private int mQuiet;
    private boolean mMore;
    private boolean mDoNotMoveCursor;
    private boolean mUnicodePlaceholders;
    private boolean mRelativePlacement;
    private char mDelete;
    private char mFeature;
    private long mAssignedId;

    /** State of the placeholder cell that is currently being assembled from its diacritics. */
    private boolean mPlaceholderPending;
    private long mPlaceholderImageId;
    private int mPlaceholderMsb;
    private int mPlaceholderBitmapNum = -1;
    private int mPlaceholderScreenRow;
    private int mPlaceholderScreenCol;
    private int mPlaceholderSrcRow;
    private int mPlaceholderSrcCol;
    private boolean mPlaceholderHasRow;
    private boolean mPlaceholderHasCol;
    private boolean mPlaceholderHasMsb;

    /** State of the last completed placeholder cell, used for the inheritance rules. */
    private int mLastPlaceholderScreenRow = -1;
    private int mLastPlaceholderScreenCol = -1;
    private int mLastPlaceholderSrcRow;
    private int mLastPlaceholderSrcCol;
    private int mLastPlaceholderMsb;
    private long mLastPlaceholderImageId;



    public TerminalKitty(TerminalSessionClient client, TerminalEmulator emulator) {
        mClient = client;
        mEmulator = emulator;
        resetCommand();
    }



    /** Handle one complete APC command, including the leading `G` character. */
    public void handle(String command) {
        if (command.length() < 2) {
            abortPending();
            return;
        }

        char first = command.charAt(0);
        if (first != 'G' && first != 'g') {
            abortPending();
            return;
        }

        int semicolonIndex = command.indexOf(';');
        String controlData;
        String payload;
        if (semicolonIndex < 0) {
            controlData = command.substring(1);
            payload = "";
        } else {
            controlData = command.substring(1, semicolonIndex);
            payload = command.substring(semicolonIndex + 1);
        }

        boolean continuation = mPending && isChunkContinuation(controlData);
        if (continuation) {
            parseControlData(controlData);
        } else {
            if (mPending) abortPending();
            resetCommand();
            parseControlData(controlData);
        }

        if (mPayload.length() + payload.length() > MAX_PENDING_PAYLOAD) {
            sendError("ENOSPC:image data too large");
            abortPending();
            return;
        }

        try {
            mPayload.append(payload);
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            sendError("ENOSPC:image data too large");
            abortPending();
            return;
        }

        if (mMore) {
            mPending = true;
            return;
        }

        mPending = false;
        dispatch();
    }

    /** Abort a partially received chunked image. */
    public void abortPending() {
        mPending = false;
        clearPayload();
        resetCommand();
    }

    /** Remove all images and placements. */
    public void reset() {
        abortPending();

        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            removePlacement(i, false);
        }
        clearPlaceholderState();
        mVirtualBitmapBytes = 0;
        mImages.clear();
        mImageNumbers.clear();
        mStoredBytes = 0;
    }



    private boolean isChunkContinuation(String controlData) {
        int index = 0;
        int length = controlData.length();
        while (index < length) {
            int comma = controlData.indexOf(',', index);
            if (comma < 0) comma = length;
            int equals = controlData.indexOf('=', index);
            if (equals < 0 || equals >= comma) return false;
            if (equals - index != 1) return false;
            char key = controlData.charAt(index);
            if (key != 'm' && key != 'q') return false;
            index = comma + 1;
        }
        return true;
    }

    private void parseControlData(String controlData) {
        int index = 0;
        int length = controlData.length();
        while (index < length) {
            int comma = controlData.indexOf(',', index);
            if (comma < 0) comma = length;
            if (comma > index) {
                int equals = controlData.indexOf('=', index);
                if (equals > index && equals < comma) {
                    parseKeyValue(controlData.charAt(index), controlData.substring(equals + 1, comma));
                }
            }
            index = comma + 1;
        }
    }

    private void parseKeyValue(char key, String value) {
        switch (key) {
            case 'a':
                mAction = value.isEmpty() ? 0 : value.charAt(0);
                break;
            case 'f':
                mFormat = (int) parseLong(value, mFormat);
                break;
            case 't':
                mTransmission = value.isEmpty() ? 'd' : value.charAt(0);
                break;
            case 'o':
                mCompression = value.isEmpty() ? 0 : value.charAt(0);
                break;
            case 's':
                mWidth = parseLong(value, mWidth);
                break;
            case 'v':
                mHeight = parseLong(value, mHeight);
                break;
            case 'i':
                mImageId = parseLong(value, mImageId);
                break;
            case 'I':
                mImageNumber = parseLong(value, mImageNumber);
                break;
            case 'p':
                mPlacementId = parseLong(value, mPlacementId);
                break;
            case 'x':
                mSourceX = parseLong(value, mSourceX);
                break;
            case 'y':
                mSourceY = parseLong(value, mSourceY);
                break;
            case 'w':
                mSourceWidth = parseLong(value, mSourceWidth);
                break;
            case 'h':
                mSourceHeight = parseLong(value, mSourceHeight);
                break;
            case 'X':
                mOffsetX = parseLong(value, mOffsetX);
                break;
            case 'Y':
                mOffsetY = parseLong(value, mOffsetY);
                break;
            case 'c':
                mColumns = parseLong(value, mColumns);
                break;
            case 'r':
                mRows = parseLong(value, mRows);
                break;
            case 'C':
                mDoNotMoveCursor = parseLong(value, 0) == 1;
                break;
            case 'q':
                mQuiet = (int) parseLong(value, mQuiet);
                break;
            case 'm':
                mMore = parseLong(value, 0) == 1;
                break;
            case 'z':
                mZIndex = parseLong(value, mZIndex);
                break;
            case 'S':
                mDataSize = parseLong(value, mDataSize);
                break;
            case 'O':
                mDataOffset = parseLong(value, mDataOffset);
                break;
            case 'U':
                mUnicodePlaceholders = parseLong(value, 0) == 1;
                break;
            case 'P':
                if (parseLong(value, 0) != 0) mRelativePlacement = true;
                break;
            case 'Q':
                if (parseLong(value, 0) != 0) mRelativePlacement = true;
                break;
            case 'd':
                mDelete = value.isEmpty() ? 0 : value.charAt(0);
                break;
            case 'e':
                mFeature = value.isEmpty() ? 0 : value.charAt(0);
                break;
            default:
                break;
        }
    }

    private static long parseLong(String value, long defaultValue) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }



    private void dispatch() {
        char action = mAction == 0 ? ACTION_TRANSMIT : mAction;
        switch (action) {
            case ACTION_TRANSMIT:
                handleTransmit(false);
                break;
            case ACTION_TRANSMIT_AND_DISPLAY:
                handleTransmit(true);
                break;
            case ACTION_PUT:
                handlePlace();
                break;
            case ACTION_DELETE:
                handleDelete();
                break;
            case ACTION_QUERY:
                handleQuery();
                break;
            default:
                sendError("ENOTSUP:unsupported action");
                break;
        }

        clearPayload();
        resetCommand();
    }



    private void handleTransmit(boolean display) {
        if (mRelativePlacement) {
            sendError("ENOTSUP:relative placements not supported");
            return;
        }

        long imageId = resolveNewImageId();
        if (imageId == Long.MIN_VALUE) {
            sendError("EINVAL:both i and I specified");
            return;
        }

        Bitmap bitmap = decodePayload();
        if (bitmap == null) {
            sendError(mDecodeErrorMessage);
            return;
        }

        if (mUnicodePlaceholders) {
            if (imageId <= 0) {
                sendError("EINVAL:image id required");
                return;
            }
            if (!storeImage(imageId, bitmap)) {
                sendError("ENOSPC:image storage quota exceeded");
                return;
            }
            if (display && !placeVirtual(bitmap, imageId)) {
                sendError("ENOSPC:failed to place image");
                return;
            }
            sendOk();
            return;
        }

        if (imageId > 0) {
            if (!storeImage(imageId, bitmap) && !display) {
                sendError("ENOSPC:image storage quota exceeded");
                return;
            }
        }

        if (display && !place(bitmap, Math.max(0, imageId), !mDoNotMoveCursor)) {
            sendError("ENOSPC:failed to place image");
            return;
        }

        sendOk();
    }

    private void handlePlace() {
        if (mRelativePlacement) {
            sendError("ENOTSUP:relative placements not supported");
            return;
        }

        long imageId = resolveExistingImageId();
        if (imageId == Long.MIN_VALUE) {
            sendError("EINVAL:both i and I specified");
            return;
        }
        if (imageId <= 0) {
            sendError("EINVAL:image id required");
            return;
        }
        if (mImageId == 0) mAssignedId = imageId;

        StoredImage image = mImages.get(imageId);
        if (image == null) {
            sendError("ENOENT:image not found");
            return;
        }

        if (mUnicodePlaceholders) {
            if (!placeVirtual(image.bitmap, imageId)) {
                sendError("ENOSPC:failed to place image");
                return;
            }
            sendOk();
            return;
        }

        if (!place(image.bitmap, imageId, !mDoNotMoveCursor)) {
            sendError("ENOSPC:failed to place image");
            return;
        }

        sendOk();
    }

    private void handleQuery() {
        if (mFeature != 0) {
            // A missing `e` in the reply tells the client that the action is unsupported.
            sendOk(featureReply());
            return;
        }

        if (mPayload.length() > 0 || mTransmission != 'd' || mWidth > 0 || mHeight > 0) {
            Bitmap bitmap = decodePayload();
            if (bitmap == null) {
                sendError(mDecodeErrorMessage);
                return;
            }
        }

        sendOk();
    }

    private String featureReply() {
        if (!supportsAction(mFeature)) return "";

        StringBuilder reply = new StringBuilder(",e=").append(mFeature);
        if (mUnicodePlaceholders) {
            char action = Character.toUpperCase(mFeature);
            if (action == Character.toUpperCase(ACTION_TRANSMIT_AND_DISPLAY)
                || action == Character.toUpperCase(ACTION_PUT)) {
                reply.append(",U=1");
            }
        }
        if (mDoNotMoveCursor) reply.append(",C=1");
        return reply.toString();
    }

    private void handleDelete() {
        char delete = mDelete == 0 ? 'a' : mDelete;
        boolean freeData = Character.isUpperCase(delete);
        char kind = Character.toLowerCase(delete);

        switch (kind) {
            case 'a':
                deleteAllPlacements(freeData);
                break;
            case 'i':
                if (!deleteByImageId(resolveExistingImageId(), freeData)) return;
                break;
            case 'n':
                if (mImageId > 0 && mImageNumber > 0) {
                    sendError("EINVAL:both i and I specified");
                    return;
                }
                deleteByImageNumber(freeData);
                break;
            case 'c':
                deleteAtCell(mEmulator.getCursorColForKitty(), mEmulator.getCursorRowForKitty(), freeData);
                break;
            case 'p':
                deleteAtCell(toCellCoordinate(mSourceX), toCellCoordinate(mSourceY), freeData);
                break;
            case 'q':
                deleteAtCell(toCellCoordinate(mSourceX), toCellCoordinate(mSourceY),
                    (int) mZIndex, freeData);
                break;
            case 'x':
                deleteByColumn(toCellCoordinate(mSourceX), freeData);
                break;
            case 'y':
                deleteByRow(toCellCoordinate(mSourceY), freeData);
                break;
            case 'z':
                deleteByZIndex((int) mZIndex, freeData);
                break;
            case 'r':
                deleteByIdRange(mSourceX, mSourceY, freeData);
                break;
            default:
                sendError("EINVAL:unsupported delete action");
                return;
        }

        sendOk();
    }



    private long resolveNewImageId() {
        if (mImageId > 0 && mImageNumber > 0) return Long.MIN_VALUE;
        if (mImageId > 0) return mImageId;
        if (mImageNumber > 0) {
            long id = mNextImageId++;
            if (id <= 0) id = mNextImageId++;
            mAssignedId = id;
            mImageNumbers.put(mImageNumber, id);
            pruneImageNumbers();
            return id;
        }
        return 0;
    }

    private void pruneImageNumbers() {
        if (mImageNumbers.size() <= MAX_STORED_IMAGES) return;

        Iterator<Map.Entry<Long, Long>> iterator = mImageNumbers.entrySet().iterator();
        while (iterator.hasNext()) {
            if (!mImages.containsKey(iterator.next().getValue())) iterator.remove();
        }
        if (mImageNumbers.size() > MAX_STORED_IMAGES) mImageNumbers.clear();
    }

    private long resolveExistingImageId() {
        if (mImageId > 0 && mImageNumber > 0) return Long.MIN_VALUE;
        if (mImageId > 0) return mImageId;
        if (mImageNumber > 0) {
            Long id = mImageNumbers.get(mImageNumber);
            return id == null ? 0 : id;
        }
        return 0;
    }

    private static boolean supportsAction(char action) {
        switch (action) {
            case ACTION_TRANSMIT:
            case ACTION_TRANSMIT_AND_DISPLAY:
            case ACTION_PUT:
            case ACTION_DELETE:
            case ACTION_QUERY:
                return true;
            default:
                return false;
        }
    }



    private boolean storeImage(long imageId, Bitmap bitmap) {
        StoredImage stored = new StoredImage(bitmap);
        if (stored.sizeBytes > MAX_STORED_BYTES) return false;

        clearPlacementsForImage(imageId);
        removeStoredImage(imageId);

        mImages.put(imageId, stored);
        mStoredBytes += stored.sizeBytes;
        evictImagesIfNeeded();
        return mImages.containsKey(imageId);
    }

    private void removeStoredImage(long imageId) {
        StoredImage removed = mImages.remove(imageId);
        if (removed != null) mStoredBytes -= removed.sizeBytes;
    }

    private void evictImagesIfNeeded() {
        while (mStoredBytes > MAX_STORED_BYTES || mImages.size() > MAX_STORED_IMAGES) {
            boolean removed = false;
            Iterator<Map.Entry<Long, StoredImage>> iterator = mImages.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Long, StoredImage> entry = iterator.next();
                if (!hasPlacements(entry.getKey())) {
                    mStoredBytes -= entry.getValue().sizeBytes;
                    iterator.remove();
                    removed = true;
                    break;
                }
            }
            if (!removed) break;
        }
    }

    private boolean hasPlacements(long imageId) {
        for (Placement placement : mPlacements) {
            if (placement.imageId == imageId) return true;
        }
        return false;
    }

    private boolean place(Bitmap source, long imageId, boolean moveCursor) {
        TerminalBuffer buffer = mEmulator.getScreen();
        int cursorCol = mEmulator.getCursorColForKitty();
        int cursorRow = mEmulator.getCursorRowForKitty();
        int cellWidth = mEmulator.getCellWidthPixels();
        int cellHeight = mEmulator.getCellHeightPixels();
        if (buffer == null || cellWidth <= 0 || cellHeight <= 0) return false;

        Bitmap prepared = prepareBitmap(source, cursorCol, cellWidth, cellHeight);
        if (prepared == null) return false;

        prunePlacements();
        int usedRows = (prepared.getHeight() + cellHeight - 1) / cellHeight;
        int[] added = buffer.addTerminalBitmap(prepared, cursorCol, cursorRow, cellWidth, cellHeight);
        if (added == null) return false;

        int bitmapNum = added[0];
        int scrollLines = added[1];
        int usedColumns = added[2];
        int top = cursorRow - (usedRows - scrollLines);

        addPlacement(buffer, imageId, mPlacementId, bitmapNum, cursorCol, top,
            usedColumns, scrollLines, mZIndex);

        if (moveCursor) {
            moveCursorAfterPlacement(cursorCol, usedColumns, scrollLines);
        }

        return true;
    }

    /**
     * Register a virtual placement for Unicode placeholders.
     *
     * No cell is written and the cursor does not move. The image is drawn in the cells that later
     * contain the placeholder character, so the host application can move it around as normal text.
     */
    private boolean placeVirtual(Bitmap source, long imageId) {
        TerminalBuffer buffer = mEmulator.getScreen();
        int cellWidth = mEmulator.getCellWidthPixels();
        int cellHeight = mEmulator.getCellHeightPixels();
        if (buffer == null || cellWidth <= 0 || cellHeight <= 0) return false;

        int columns = (int) Math.max(0, Math.min(mColumns, Integer.MAX_VALUE));
        int rows = (int) Math.max(0, Math.min(mRows, Integer.MAX_VALUE));
        if (columns <= 0) columns = Math.max(1, (source.getWidth() + cellWidth - 1) / cellWidth);
        if (rows <= 0) rows = Math.max(1, (source.getHeight() + cellHeight - 1) / cellHeight);

        long maxPixels = TerminalBitmap.MAX_BITMAP_SIZE / 4L;
        int maxColumns = Math.max(1, MAX_BITMAP_DIMENSION / cellWidth);
        if ((long) maxColumns * cellWidth * cellHeight > maxPixels) {
            maxColumns = (int) Math.max(1, maxPixels / cellHeight / cellWidth);
        }
        if (columns > maxColumns) columns = maxColumns;

        int maxRows = Math.max(1, MAX_BITMAP_DIMENSION / cellHeight);
        long gridPixels = (long) columns * cellWidth * cellHeight;
        if (gridPixels > 0 && maxRows > maxPixels / gridPixels) {
            maxRows = (int) Math.max(1, maxPixels / gridPixels);
        }
        if (rows > maxRows) rows = maxRows;

        long gridBytes = (long) columns * cellWidth * rows * cellHeight * 4L;
        if (gridBytes <= 0 || gridBytes > MAX_VIRTUAL_BITMAP_BYTES) return false;
        prunePlacements();
        while (mVirtualBitmapBytes + gridBytes > MAX_VIRTUAL_BITMAP_BYTES) {
            if (!removeOldestVirtualPlacement()) return false;
        }

        Bitmap prepared = prepareGridBitmap(source, columns, rows, cellWidth, cellHeight);
        if (prepared == null) return false;

        int bitmapNum = mEmulator.addVirtualTerminalBitmap(prepared, cellWidth, cellHeight, rows);
        if (bitmapNum < 0) return false;

        Placement placement = new Placement(buffer, imageId, mPlacementId, bitmapNum,
            0, 0, columns, rows, mZIndex);
        placement.virtual = true;
        placement.bitmapBytes = gridBytes;
        replacePlacement(placement);
        mVirtualBitmapBytes += gridBytes;
        return true;
    }

    /** Remove the oldest virtual placement to make room for a new one. */
    private boolean removeOldestVirtualPlacement() {
        for (int i = 0; i < mPlacements.size(); i++) {
            if (mPlacements.get(i).virtual) {
                removePlacement(i, false);
                return true;
            }
        }
        return false;
    }

    /** Scale the source image into a virtual placement grid, preserving its aspect ratio. */
    private Bitmap prepareGridBitmap(Bitmap source, int columns, int rows, int cellWidth, int cellHeight) {
        long boxPixels = (long) columns * cellWidth * rows * cellHeight;
        if (boxPixels <= 0 || boxPixels > MAX_IMAGE_PIXELS) return null;

        int imageWidth = source.getWidth();
        int imageHeight = source.getHeight();
        if (imageWidth <= 0 || imageHeight <= 0) return null;

        int sourceX = (int) Math.max(0, Math.min(mSourceX, imageWidth - 1));
        int sourceY = (int) Math.max(0, Math.min(mSourceY, imageHeight - 1));
        int sourceWidth = mSourceWidth > 0
            ? (int) Math.min(mSourceWidth, imageWidth - sourceX)
            : imageWidth - sourceX;
        int sourceHeight = mSourceHeight > 0
            ? (int) Math.min(mSourceHeight, imageHeight - sourceY)
            : imageHeight - sourceY;
        if (sourceWidth <= 0 || sourceHeight <= 0) return null;

        int boxWidth = columns * cellWidth;
        int boxHeight = rows * cellHeight;
        double scale = Math.min(boxWidth / (double) sourceWidth, boxHeight / (double) sourceHeight);
        int targetWidth = Math.min(boxWidth, Math.max(1, (int) Math.round(sourceWidth * scale)));
        int targetHeight = Math.min(boxHeight, Math.max(1, (int) Math.round(sourceHeight * scale)));
        int left = (boxWidth - targetWidth) / 2;
        int top = (boxHeight - targetHeight) / 2;

        try {
            Bitmap prepared = Bitmap.createBitmap(boxWidth, boxHeight, Bitmap.Config.ARGB_8888);
            prepared.eraseColor(0);
            Canvas canvas = new Canvas(prepared);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            Rect src = new Rect(sourceX, sourceY, sourceX + sourceWidth, sourceY + sourceHeight);
            Rect dst = new Rect(left, top, left + targetWidth, top + targetHeight);
            canvas.drawBitmap(source, src, dst, paint);
            return prepared;
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            Logger.logError(mClient, LOG_TAG, "Draw kitty placeholder bitmap failed: " + t.getMessage());
            return null;
        }
    }

    private void moveCursorAfterPlacement(int cursorCol, int usedColumns, int scrollLines) {
        int columns = mEmulator.getColumns();
        int col = cursorCol + usedColumns;
        int linefeeds = scrollLines;

        if (col >= columns) {
            col -= columns;
            linefeeds += 1;
        }

        for (; linefeeds > 0; linefeeds--) {
            mEmulator.linefeedForKitty();
        }

        mEmulator.setCursorColForKitty(Math.min(col, columns - 1));
    }

    private Bitmap prepareBitmap(Bitmap source, int cursorCol, int cellWidth, int cellHeight) {
        int imageWidth = source.getWidth();
        int imageHeight = source.getHeight();
        if (imageWidth <= 0 || imageHeight <= 0) return null;

        int sourceX = (int) Math.max(0, Math.min(mSourceX, imageWidth - 1));
        int sourceY = (int) Math.max(0, Math.min(mSourceY, imageHeight - 1));
        int sourceWidth = mSourceWidth > 0
            ? (int) Math.min(mSourceWidth, imageWidth - sourceX)
            : imageWidth - sourceX;
        int sourceHeight = mSourceHeight > 0
            ? (int) Math.min(mSourceHeight, imageHeight - sourceY)
            : imageHeight - sourceY;
        if (sourceWidth <= 0 || sourceHeight <= 0) return null;

        int maxColumns = Math.max(1, mEmulator.getColumns() - cursorCol);
        long maxPixels = TerminalBitmap.MAX_BITMAP_SIZE / 4L;
        if ((long) maxColumns * cellWidth > MAX_BITMAP_DIMENSION) {
            maxColumns = Math.max(1, MAX_BITMAP_DIMENSION / cellWidth);
        }
        if ((long) maxColumns * cellWidth * cellHeight > maxPixels) {
            maxColumns = (int) Math.max(1, maxPixels / cellHeight / cellWidth);
        }
        int maxPaddedWidth = maxColumns * cellWidth;
        long maxRowsByMemory = Math.max(1L, maxPixels / maxPaddedWidth / cellHeight);
        int maxRows = (int) Math.max(1L, Math.min(maxRowsByMemory, MAX_BITMAP_DIMENSION / cellHeight));

        int columns = (int) Math.max(0, Math.min(mColumns, mEmulator.getColumns()));
        int rows = (int) Math.max(0, Math.min(mRows, maxRows));
        int offsetX = (int) Math.max(0, Math.min(mOffsetX, cellWidth - 1));
        int offsetY = (int) Math.max(0, Math.min(mOffsetY, cellHeight - 1));

        int boxWidth = columns > 0 ? columns * cellWidth : 0;
        int boxHeight = rows > 0 ? rows * cellHeight : 0;

        int targetWidth;
        int targetHeight;
        int leftPad = 0;
        int topPad = 0;

        if (boxWidth > 0 && boxHeight > 0) {
            double scale = Math.min(boxWidth / (double) sourceWidth, boxHeight / (double) sourceHeight);
            targetWidth = Math.min(boxWidth, toDimension(sourceWidth * scale));
            targetHeight = Math.min(boxHeight, toDimension(sourceHeight * scale));
            leftPad = (boxWidth - targetWidth) / 2;
            topPad = (boxHeight - targetHeight) / 2;
        } else if (boxWidth > 0) {
            targetWidth = boxWidth;
            targetHeight = toDimension(sourceHeight * (boxWidth / (double) sourceWidth));
        } else if (boxHeight > 0) {
            targetHeight = boxHeight;
            targetWidth = toDimension(sourceWidth * (boxHeight / (double) sourceHeight));
        } else {
            targetWidth = sourceWidth;
            targetHeight = sourceHeight;
        }

        int usedColumns = columns > 0 ? columns : (targetWidth + cellWidth - 1) / cellWidth;
        if (usedColumns > maxColumns) usedColumns = maxColumns;
        if (usedColumns < 1) usedColumns = 1;
        int usedRows = rows > 0 ? rows : (targetHeight + cellHeight - 1) / cellHeight;
        if (usedRows > maxRows) usedRows = maxRows;
        if (usedRows < 1) usedRows = 1;

        int paddedWidth = usedColumns * cellWidth;
        int paddedHeight = usedRows * cellHeight;
        int left = offsetX + leftPad;
        int top = offsetY + topPad;

        if (sourceX == 0 && sourceY == 0 && sourceWidth == imageWidth && sourceHeight == imageHeight
            && left == 0 && top == 0 && paddedWidth == imageWidth && paddedHeight == imageHeight) {
            return source;
        }

        Bitmap prepared;
        try {
            prepared = Bitmap.createBitmap(paddedWidth, paddedHeight, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            Logger.logError(mClient, LOG_TAG, "Create kitty image bitmap failed: " + t.getMessage());
            return null;
        }

        try {
            prepared.eraseColor(0);
            Canvas canvas = new Canvas(prepared);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            Rect src = new Rect(sourceX, sourceY, sourceX + sourceWidth, sourceY + sourceHeight);
            Rect dst = new Rect(left, top, left + targetWidth, top + targetHeight);
            canvas.drawBitmap(source, src, dst, paint);
            return prepared;
        } catch (Throwable t) {
            prepared.recycle();
            if (t instanceof OutOfMemoryError) System.gc();
            Logger.logError(mClient, LOG_TAG, "Draw kitty image bitmap failed: " + t.getMessage());
            return null;
        }
    }

    private static int toDimension(double value) {
        long pixels = Math.round(value);
        if (pixels < 1) return 1;
        if (pixels > MAX_IMAGE_PIXELS) return MAX_IMAGE_PIXELS;
        return (int) pixels;
    }



    private boolean addPlacement(TerminalBuffer buffer, long imageId, long placementId, int bitmapNum,
                                 int left, int top, int columns, int rows, long zIndex) {
        replacePlacement(new Placement(buffer, imageId, placementId, bitmapNum,
            left, top, columns, rows, zIndex));
        return true;
    }

    /** Add a placement, replacing an existing placement with the same image and placement id. */
    private void replacePlacement(Placement placement) {
        if (placement.imageId > 0 && placement.placementId > 0) {
            for (int i = mPlacements.size() - 1; i >= 0; i--) {
                Placement existing = mPlacements.get(i);
                if (existing.imageId == placement.imageId
                    && existing.placementId == placement.placementId) {
                    removePlacement(i, false);
                }
            }
        }

        mPlacements.add(placement);
    }

    private void prunePlacements() {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (!placement.buffer.hasTerminalBitmap(placement.bitmapNum)) {
                mPlacements.remove(i);
            }
        }

        while (mPlacements.size() >= MAX_PLACEMENTS) {
            removePlacement(0, false);
        }
    }

    private void clearPlacementsForImage(long imageId) {
        clearPlacementsForImage(imageId, 0);
    }

    private void clearPlacementsForImage(long imageId, long placementId) {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (placement.imageId == imageId
                && (placementId <= 0 || placement.placementId == placementId)) {
                removePlacement(i, false);
            }
        }
    }

    private void removePlacement(int index, boolean freeData) {
        Placement placement = mPlacements.remove(index);
        if (placement.virtual) {
            mVirtualBitmapBytes = Math.max(0, mVirtualBitmapBytes - placement.bitmapBytes);
            // Virtual placements are shared with both buffers so placeholders in either buffer
            // lose the image at the same time.
            mEmulator.clearTerminalBitmapForKitty(placement.bitmapNum, true);
        } else {
            placement.buffer.clearTerminalBitmap(placement.bitmapNum);
        }
        if (freeData && placement.imageId > 0 && !hasPlacements(placement.imageId)) {
            removeStoredImage(placement.imageId);
        }
    }

    private void deleteAllPlacements(boolean freeData) {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            // Virtual placements have no location on the screen, so a delete of visible
            // placements does not affect them.
            if (!freeData && mPlacements.get(i).virtual) continue;
            removePlacement(i, freeData);
        }

        if (freeData) {
            mImages.clear();
            mImageNumbers.clear();
            mStoredBytes = 0;
        }
    }

    private boolean deleteByImageId(long imageId, boolean freeData) {
        if (imageId == Long.MIN_VALUE) {
            sendError("EINVAL:both i and I specified");
            return false;
        }
        if (imageId <= 0) return true;

        clearPlacementsForImage(imageId, mPlacementId);
        if (freeData && !hasPlacements(imageId)) removeStoredImage(imageId);
        return true;
    }

    private void deleteByImageNumber(boolean freeData) {
        Long imageId = mImageNumbers.get(mImageNumber);
        if (imageId == null) return;
        clearPlacementsForImage(imageId, mPlacementId);
        if (freeData && !hasPlacements(imageId)) {
            removeStoredImage(imageId);
            mImageNumbers.remove(mImageNumber);
        }
    }

    private void deleteAtCell(int column, int row, boolean freeData) {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (placement.virtual) continue;
            if (column >= placement.left && column < placement.left + placement.columns
                && row >= placement.top && row < placement.top + placement.rows) {
                removePlacement(i, freeData);
            }
        }
    }

    private void deleteAtCell(int column, int row, int zIndex, boolean freeData) {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (placement.virtual) continue;
            if (column >= placement.left && column < placement.left + placement.columns
                && row >= placement.top && row < placement.top + placement.rows
                && placement.zIndex == zIndex) {
                removePlacement(i, freeData);
            }
        }
    }

    private void deleteByColumn(int column, boolean freeData) {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (placement.virtual) continue;
            if (column >= placement.left && column < placement.left + placement.columns) {
                removePlacement(i, freeData);
            }
        }
    }

    private void deleteByRow(int row, boolean freeData) {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (placement.virtual) continue;
            if (row >= placement.top && row < placement.top + placement.rows) {
                removePlacement(i, freeData);
            }
        }
    }

    private void deleteByZIndex(int zIndex, boolean freeData) {
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (placement.virtual) continue;
            if (placement.zIndex == zIndex) {
                removePlacement(i, freeData);
            }
        }
    }

    private void deleteByIdRange(long from, long to, boolean freeData) {
        if (from <= 0 || to < from) return;
        ArrayList<Long> ids = new ArrayList<>(mImages.keySet());
        for (Long id : ids) {
            if (id >= from && id <= to) {
                clearPlacementsForImage(id);
                if (freeData && !hasPlacements(id)) removeStoredImage(id);
            }
        }
    }

    /** Convert a 1-based control data cell coordinate to a 0-based cell coordinate. */
    private static int toCellCoordinate(long value) {
        return (int) Math.max(0, Math.min(value - 1, Integer.MAX_VALUE));
    }



    private Bitmap decodePayload() {
        mDecodeErrorMessage = "EINVAL:failed to decode image";

        byte[] data;
        try {
            data = readPayloadBytes();
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            Logger.logError(mClient, LOG_TAG, "Read kitty image payload failed: " + t.getMessage());
            return null;
        }
        if (data == null) return null;

        if (mCompression != 0 && mCompression != 'z') return null;
        if (mCompression == 'z') {
            data = inflate(data);
            if (data == null) return null;
        }

        if (mFormat == 100) return decodePng(data);
        if (mFormat == 24 || mFormat == 32) return decodeRgb(data);
        if (mFormat == 8 || mFormat == 16) return decodeIndexed(data);
        return null;
    }

    private byte[] readPayloadBytes() {
        if (mTransmission == 'f' || mTransmission == 't') {
            String path;
            try {
                path = new String(Base64.decode(mPayload.toString(), Base64.DEFAULT), StandardCharsets.UTF_8);
            } catch (Throwable t) {
                mDecodeErrorMessage = "EBADF:Failed to read image file";
                return null;
            }
            byte[] data = readFile(path, mTransmission == 't');
            if (data == null) mDecodeErrorMessage = "EBADF:Failed to read image file";
            return data;
        }
        if (mTransmission == 's') return readSharedMemory();
        if (mTransmission != 'd') {
            mDecodeErrorMessage = "ENOTSUP:unsupported transmission medium";
            return null;
        }

        String encoded = mPayload.toString();
        if (encoded.isEmpty()) return null;
        try {
            return Base64.decode(encoded, Base64.DEFAULT);
        } catch (Throwable t) {
            return null;
        }
    }

    private byte[] readFile(String path, boolean temporary) {
        if (path == null || path.isEmpty()) return null;

        File file = new File(path);
        try {
            String canonicalPath = file.getCanonicalPath();
            if (isSensitivePath(canonicalPath)) return null;
            if (!file.isFile()) return null;

            long fileLength = file.length();
            long offset = Math.max(0, mDataOffset);
            if (offset > fileLength) return null;

            long available = fileLength - offset;
            if (mDataSize > 0 && mDataSize > available) return null;
            long toRead = mDataSize > 0 ? mDataSize : available;
            if (toRead <= 0 || toRead > MAX_PENDING_PAYLOAD) return null;

            byte[] data = new byte[(int) toRead];
            try (FileInputStream input = new FileInputStream(file)) {
                long skipped = 0;
                while (skipped < offset) {
                    long count = input.skip(offset - skipped);
                    if (count <= 0) break;
                    skipped += count;
                }

                int read = 0;
                while (read < data.length) {
                    int count = input.read(data, read, data.length - read);
                    if (count < 0) break;
                    read += count;
                }
                if (read != data.length) return null;
            }

            if (temporary && isTemporaryImagePath(canonicalPath)) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
            return data;
        } catch (Throwable t) {
            Logger.logError(mClient, LOG_TAG, "Read kitty image file failed: " + t.getMessage());
            return null;
        }
    }

    /**
     * Read a POSIX shared memory object sent with `t=s`.
     *
     * The terminal emulator runs on the same device as the client and shares its uid, but not its
     * mount namespace. Termux clients keep shared memory objects in their temporary directory, so
     * the known temporary directories are searched for the object name.
     */
    private byte[] readSharedMemory() {
        String name;
        try {
            name = new String(Base64.decode(mPayload.toString(), Base64.DEFAULT), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            mDecodeErrorMessage = "EBADF:Failed to read image file";
            return null;
        }

        int start = name.startsWith("/") ? 1 : 0;
        String baseName = name.substring(start);
        if (baseName.isEmpty() || baseName.indexOf('/') >= 0 || baseName.indexOf('\0') >= 0
            || baseName.equals(".") || baseName.equals("..")) {
            mDecodeErrorMessage = "EBADF:Failed to read image file";
            return null;
        }

        ArrayList<String> directories = new ArrayList<>();
        for (String directory : SHARED_MEMORY_DIRS) directories.add(directory);
        String temporaryDirectory = System.getProperty("java.io.tmpdir");
        if (temporaryDirectory != null) directories.add(temporaryDirectory);

        for (String directory : directories) {
            File file = new File(directory, baseName);
            try {
                String canonicalDirectory = new File(directory).getCanonicalPath();
                String canonicalPath = file.getCanonicalPath();
                if (canonicalPath.equals(canonicalDirectory) || !isUnder(canonicalPath, canonicalDirectory)) {
                    continue;
                }
                if (!file.isFile()) continue;

                byte[] data = readSharedMemoryFile(file);
                if (data == null) continue;

                // Kitty names its objects `kitty-shm-...`. Deleting other files in a temporary
                // directory would be unsafe, so only those objects are unlinked.
                if (baseName.startsWith("kitty")) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
                return data;
            } catch (Throwable t) {
                Logger.logError(mClient, LOG_TAG, "Read kitty shared memory failed: " + t.getMessage());
            }
        }

        mDecodeErrorMessage = "EBADF:Failed to read image file";
        return null;
    }

    private byte[] readSharedMemoryFile(File file) {
        long fileLength = file.length();
        long offset = Math.max(0, mDataOffset);
        if (offset > fileLength) return null;

        long available = fileLength - offset;
        if (mDataSize > 0 && mDataSize > available) return null;
        long toRead = mDataSize > 0 ? mDataSize : available;
        if (toRead <= 0 || toRead > MAX_PENDING_PAYLOAD) return null;

        byte[] data = new byte[(int) toRead];
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            input.seek(offset);
            input.readFully(data);
            return data;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isSensitivePath(String canonicalPath) {
        if (isUnder(canonicalPath, "/dev/shm")) return false;
        return isUnder(canonicalPath, "/proc")
            || isUnder(canonicalPath, "/sys")
            || isUnder(canonicalPath, "/dev")
            || canonicalPath.contains("/shared_prefs/")
            || canonicalPath.contains("/databases/");
    }

    private static boolean isTemporaryImagePath(String canonicalPath) {
        if (!canonicalPath.contains("tty-graphics-protocol")) return false;

        String[] tempDirectories = {
            System.getProperty("java.io.tmpdir"),
            System.getenv("TMPDIR"),
            "/tmp",
            "/dev/shm"
        };
        for (String directory : tempDirectories) {
            if (directory == null || directory.isEmpty()) continue;
            try {
                if (isUnder(canonicalPath, new File(directory).getCanonicalPath())) return true;
            } catch (Throwable ignored) {
                // Ignore an unusable candidate directory.
            }
        }
        return false;
    }

    private static boolean isUnder(String path, String directory) {
        if (directory.endsWith("/")) directory = directory.substring(0, directory.length() - 1);
        return path.equals(directory) || path.startsWith(directory + "/");
    }

    private byte[] inflate(byte[] data) {
        Inflater inflater = new Inflater();
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream(Math.max(64, data.length * 2));
            inflater.setInput(data);
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int count = inflater.inflate(buffer);
                if (count == 0) return null;
                output.write(buffer, 0, count);
                if (output.size() > MAX_PENDING_PAYLOAD) return null;
            }
            return output.toByteArray();
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            return null;
        } finally {
            inflater.end();
        }
    }

    private Bitmap decodePng(byte[] data) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            if ((long) bounds.outWidth * bounds.outHeight > MAX_IMAGE_PIXELS) return null;

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            options.inScaled = false;
            int sampleSize = 1;
            while ((bounds.outWidth + sampleSize - 1) / sampleSize > MAX_BITMAP_DIMENSION
                || (bounds.outHeight + sampleSize - 1) / sampleSize > MAX_BITMAP_DIMENSION) {
                sampleSize *= 2;
            }
            options.inSampleSize = sampleSize;
            Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
            return isValidBitmap(bitmap) ? bitmap : null;
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            return null;
        }
    }

    private Bitmap decodeRgb(byte[] data) {
        if (mWidth <= 0 || mHeight <= 0
            || mWidth > MAX_BITMAP_DIMENSION || mHeight > MAX_BITMAP_DIMENSION) {
            return null;
        }
        int width = (int) mWidth;
        int height = (int) mHeight;
        if ((long) width * height > MAX_IMAGE_PIXELS) return null;

        int bytesPerPixel = mFormat == 24 ? 3 : 4;
        long needed = (long) width * height * bytesPerPixel;
        if (data.length < needed) return null;

        try {
            int[] pixels = new int[width * height];
            for (int pixel = 0, index = 0; pixel < pixels.length; pixel++, index += bytesPerPixel) {
                int red = data[index] & 0xff;
                int green = data[index + 1] & 0xff;
                int blue = data[index + 2] & 0xff;
                int alpha = bytesPerPixel == 3 ? 0xff : data[index + 3] & 0xff;
                pixels[pixel] = (alpha << 24) | (red << 16) | (green << 8) | blue;
            }

            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            return isValidBitmap(bitmap) ? bitmap : null;
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            return null;
        }
    }

    private Bitmap decodeIndexed(byte[] data) {
        if (mWidth <= 0 || mHeight <= 0
            || mWidth > MAX_BITMAP_DIMENSION || mHeight > MAX_BITMAP_DIMENSION) {
            return null;
        }
        int width = (int) mWidth;
        int height = (int) mHeight;
        if ((long) width * height > MAX_IMAGE_PIXELS) return null;

        int bytesPerPixel = mFormat == 8 ? 1 : 2;
        long needed = (long) width * height * bytesPerPixel;
        if (data.length < needed) return null;

        try {
            int[] pixels = new int[width * height];
            for (int pixel = 0, index = 0; pixel < pixels.length; pixel++, index += bytesPerPixel) {
                int color = colorForIndex(data[index] & 0xff);
                int alpha = bytesPerPixel == 1 ? 0xff : data[index + 1] & 0xff;
                pixels[pixel] = (alpha << 24) | (color & 0x00ffffff);
            }

            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            return isValidBitmap(bitmap) ? bitmap : null;
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            return null;
        }
    }

    private int colorForIndex(int index) {
        int[] colors = mEmulator.mColors.mCurrentColors;
        if (index < 248) {
            return index < colors.length ? colors[index] : colors[TextStyle.COLOR_INDEX_FOREGROUND];
        }
        switch (index) {
            case 248:
                return colors[TextStyle.COLOR_INDEX_BACKGROUND];
            case 249:
            case 251:
            case 254:
            case 255:
                return colors[TextStyle.COLOR_INDEX_FOREGROUND];
            case 250:
            case 253:
                return colors[TextStyle.COLOR_INDEX_BACKGROUND];
            case 252:
                return colors[TextStyle.COLOR_INDEX_CURSOR];
            default:
                return colors[TextStyle.COLOR_INDEX_FOREGROUND];
        }
    }

    private static boolean isValidBitmap(Bitmap bitmap) {
        return bitmap != null && bitmap.getAllocationByteCount() <= TerminalBitmap.MAX_BITMAP_SIZE;
    }



    private void sendOk() {
        sendOk("");
    }

    private void sendOk(String extra) {
        if (mQuiet >= 1 || !hasResponseTarget()) return;

        StringBuilder response = new StringBuilder(32);
        response.append("\033_G");
        appendResponseTarget(response);
        if (extra != null) response.append(extra);
        response.append(";OK\033\\");
        mEmulator.writeForKitty(response.toString());
    }

    private void sendError(String message) {
        if (mQuiet >= 2 || !hasResponseTarget()) return;

        StringBuilder response = new StringBuilder(48);
        response.append("\033_G");
        appendResponseTarget(response);
        response.append(';').append(message).append("\033\\");
        mEmulator.writeForKitty(response.toString());
    }

    private boolean hasResponseTarget() {
        return mAssignedId > 0 || mImageId > 0 || mImageNumber > 0;
    }

    private void appendResponseTarget(StringBuilder response) {
        boolean hasTarget = false;
        if (mAssignedId > 0) {
            response.append("i=").append(mAssignedId);
            hasTarget = true;
        } else if (mImageId > 0) {
            response.append("i=").append(mImageId);
            hasTarget = true;
        }
        if (mImageNumber > 0) {
            if (hasTarget) response.append(',');
            response.append("I=").append(mImageNumber);
            hasTarget = true;
        }
        if (mPlacementId > 0) {
            if (hasTarget) response.append(',');
            response.append("p=").append(mPlacementId);
        }
    }



    /** Fast check used on the hot text path; true when the code point may be consumed as a placeholder. */
    boolean mayConsumePlaceholder(int codePoint) {
        return codePoint == PLACEHOLDER_CODE_POINT || mPlaceholderPending;
    }

    /**
     * Handle a code point that belongs to a Unicode placeholder cell.
     *
     * The placeholder character consumes one cell and the diacritics that follow it select the
     * source cell of the virtual image.
     *
     * @return True if the code point was consumed by the placeholder.
     */
    public boolean handlePlaceholderCodePoint(int codePoint, long style) {
        if (codePoint == PLACEHOLDER_CODE_POINT) {
            finishPlaceholder();
            startPlaceholder(style);
            return true;
        }

        if (!mPlaceholderPending) return false;

        Integer index = DIACRITIC_INDICES.get(codePoint);
        if (index == null) {
            finishPlaceholder();
            return false;
        }

        addPlaceholderDiacritic(index);
        return true;
    }

    private void startPlaceholder(long style) {
        long imageId = imageIdForStyle(style);
        int cursorRow = mEmulator.getCursorRowForKitty();
        int cursorCol = mEmulator.getCursorColForKitty();
        boolean inherit = mLastPlaceholderScreenRow == cursorRow
            && mLastPlaceholderScreenCol + 1 == cursorCol
            && mLastPlaceholderImageId == imageId;

        mPlaceholderImageId = imageId;
        mPlaceholderSrcRow = inherit ? mLastPlaceholderSrcRow : 0;
        mPlaceholderSrcCol = inherit ? mLastPlaceholderSrcCol + 1 : 0;
        mPlaceholderMsb = inherit ? mLastPlaceholderMsb : 0;
        mPlaceholderHasRow = false;
        mPlaceholderHasCol = false;
        mPlaceholderHasMsb = false;

        mPlaceholderBitmapNum = findVirtualBitmapNum(currentPlaceholderImageId());
        int[] cell = mEmulator.writeKittyPlaceholderCell(mPlaceholderBitmapNum,
            mPlaceholderSrcCol, mPlaceholderSrcRow);
        mPlaceholderScreenRow = cell[0];
        mPlaceholderScreenCol = cell[1];
        mPlaceholderPending = true;
    }

    private void addPlaceholderDiacritic(int index) {
        if (!mPlaceholderHasRow) {
            mPlaceholderSrcRow = index;
            mPlaceholderHasRow = true;
        } else if (!mPlaceholderHasCol) {
            mPlaceholderSrcCol = index;
            mPlaceholderHasCol = true;
        } else if (!mPlaceholderHasMsb) {
            mPlaceholderMsb = index;
            mPlaceholderHasMsb = true;
        } else {
            return;
        }
        refreshPlaceholderCell();
    }

    private void finishPlaceholder() {
        if (!mPlaceholderPending) return;
        mPlaceholderPending = false;

        boolean adjacent = mLastPlaceholderScreenRow == mPlaceholderScreenRow
            && mLastPlaceholderScreenCol + 1 == mPlaceholderScreenCol
            && mLastPlaceholderImageId == mPlaceholderImageId;

        if (!mPlaceholderHasRow) {
            if (adjacent) {
                mPlaceholderSrcRow = mLastPlaceholderSrcRow;
                if (!mPlaceholderHasCol) mPlaceholderSrcCol = mLastPlaceholderSrcCol + 1;
                if (!mPlaceholderHasMsb) mPlaceholderMsb = mLastPlaceholderMsb;
            } else if (!mPlaceholderHasCol) {
                mPlaceholderSrcCol = 0;
            }
        } else if (!mPlaceholderHasCol) {
            mPlaceholderSrcCol = (adjacent && mLastPlaceholderSrcRow == mPlaceholderSrcRow)
                ? mLastPlaceholderSrcCol + 1 : 0;
        }

        if (!mPlaceholderHasMsb && adjacent
            && mLastPlaceholderSrcRow == mPlaceholderSrcRow
            && mLastPlaceholderSrcCol + 1 == mPlaceholderSrcCol) {
            mPlaceholderMsb = mLastPlaceholderMsb;
        }

        refreshPlaceholderCell();

        mLastPlaceholderImageId = mPlaceholderImageId;
        mLastPlaceholderScreenRow = mPlaceholderScreenRow;
        mLastPlaceholderScreenCol = mPlaceholderScreenCol;
        mLastPlaceholderSrcRow = mPlaceholderSrcRow;
        mLastPlaceholderSrcCol = mPlaceholderSrcCol;
        mLastPlaceholderMsb = mPlaceholderMsb;
    }

    private void refreshPlaceholderCell() {
        mPlaceholderBitmapNum = findVirtualBitmapNum(currentPlaceholderImageId());
        mEmulator.updateKittyPlaceholderCell(mPlaceholderScreenRow, mPlaceholderScreenCol,
            mPlaceholderBitmapNum, mPlaceholderSrcCol, mPlaceholderSrcRow);
    }

    private long currentPlaceholderImageId() {
        return (mPlaceholderImageId & 0xffffffL) | ((long) mPlaceholderMsb << 24);
    }

    private int findVirtualBitmapNum(long imageId) {
        if (imageId <= 0) return -1;
        for (int i = mPlacements.size() - 1; i >= 0; i--) {
            Placement placement = mPlacements.get(i);
            if (placement.virtual && placement.imageId == imageId) return placement.bitmapNum;
        }
        return -1;
    }

    /** Decode the image id that a placeholder cell carries in its foreground color. */
    private static long imageIdForStyle(long style) {
        int color = TextStyle.decodeForeColor(style);
        if ((color & 0xff000000) == 0xff000000) return color & 0xffffff;
        if (color >= 0 && color < 256) return color;
        return 0;
    }

    private void clearPlaceholderState() {
        mPlaceholderPending = false;
        mLastPlaceholderScreenRow = -1;
        mLastPlaceholderScreenCol = -1;
        mLastPlaceholderSrcRow = 0;
        mLastPlaceholderSrcCol = 0;
        mLastPlaceholderMsb = 0;
        mLastPlaceholderImageId = 0;
    }

    private static HashMap<Integer, Integer> buildDiacriticIndices() {
        HashMap<Integer, Integer> indices = new HashMap<>(DIACRITICS.length);
        for (int i = 0; i < DIACRITICS.length; i++) {
            indices.put(DIACRITICS[i], i);
        }
        return indices;
    }

    private void resetCommand() {
        mAction = 0;
        mFormat = 32;
        mTransmission = 'd';
        mCompression = 0;
        mWidth = 0;
        mHeight = 0;
        mImageId = 0;
        mImageNumber = 0;
        mPlacementId = 0;
        mSourceX = 0;
        mSourceY = 0;
        mSourceWidth = 0;
        mSourceHeight = 0;
        mOffsetX = 0;
        mOffsetY = 0;
        mColumns = 0;
        mRows = 0;
        mZIndex = 0;
        mDataSize = 0;
        mDataOffset = 0;
        mQuiet = 0;
        mMore = false;
        mDoNotMoveCursor = false;
        mUnicodePlaceholders = false;
        mRelativePlacement = false;
        mDelete = 0;
        mFeature = 0;
        mAssignedId = 0;
        clearPayload();
    }

    private void clearPayload() {
        if (mPayload.capacity() > 1024 * 1024) {
            mPayload = new StringBuilder(4096);
        } else {
            mPayload.setLength(0);
        }
    }

}
