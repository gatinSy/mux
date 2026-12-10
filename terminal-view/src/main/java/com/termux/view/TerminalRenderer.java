package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;

import androidx.annotation.Nullable;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalBitmap;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

/**
 * Renderer of a {@link TerminalEmulator} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 */
public final class TerminalRenderer {

    final int mTextSize;
    final Typeface mTypeface;
    /** Optional separate bold typeface, or {@code null} to fake bold on the normal typeface. */
    @Nullable
    final Typeface mBoldTypeface;
    /** Optional separate italic typeface, or {@code null} to skew the normal typeface. */
    @Nullable
    final Typeface mItalicTypeface;
    /** Optional separate bold italic typeface, or {@code null} to fall back to the other styles. */
    @Nullable
    final Typeface mBoldItalicTypeface;
    private final Paint mTextPaint = new Paint();
    private final Paint mBoldPaint = new Paint();
    private final Paint mItalicPaint = new Paint();
    private final Paint mBoldItalicPaint = new Paint();
    /** Paint and path reused for the kitty styled underlines. */
    private final Paint mUnderlinePaint = new Paint();
    private final Path mUnderlinePath = new Path();

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;

    private final float[] asciiMeasures = new float[127];
    /** Whether every printable ASCII glyph measures exactly one cell in the current typeface. */
    private final boolean mAsciiWidthsMatchFontWidth;
    /** Reused source and destination rectangles for bitmap cells to avoid per-cell allocations. */
    private final Rect mBitmapSrcRect = new Rect();
    private final RectF mBitmapDestRect = new RectF();
    /** Reused clip bounds so partial invalidations can skip rows outside the dirty region. */
    private final Rect mClipRect = new Rect();

    /**
     * Cache of code point widths measured by {@link Paint}. Measuring non-ASCII glyphs is a native
     * call that used to run for every cell of every row on every frame. The cache is open addressed
     * with plain arrays so that it never allocates or boxes a key.
     */
    private static final int MEASURED_WIDTHS_CACHE_SIZE = 1024;
    private static final int MEASURED_WIDTHS_CACHE_MASK = MEASURED_WIDTHS_CACHE_SIZE - 1;
    private static final int MEASURED_WIDTHS_CACHE_MAX_PROBES = 4;
    private final int[] mMeasuredWidthsCacheKeys = new int[MEASURED_WIDTHS_CACHE_SIZE];
    private final float[] mMeasuredWidthsCacheValues = new float[MEASURED_WIDTHS_CACHE_SIZE];

    /** Paint state as last applied, so a run only touches the native paint when it differs. */
    private final PaintState mTextPaintState = new PaintState();
    private final PaintState mBoldPaintState = new PaintState();
    private final PaintState mItalicPaintState = new PaintState();
    private final PaintState mBoldItalicPaintState = new PaintState();

    /** Paint selected for the run being drawn, reused to avoid per-run allocations. */
    private Paint mSelectedPaint = mTextPaint;
    private PaintState mSelectedPaintState = mTextPaintState;
    private boolean mSelectedFakeBold;
    private boolean mSelectedSkewItalic;
    /** Whether the selected paint uses a dedicated typeface instead of the normal one. */
    private boolean mSelectedDedicatedTypeface;

    public TerminalRenderer(int textSize, Typeface typeface) {
        this(textSize, typeface, null, null, null);
    }

    public TerminalRenderer(int textSize, Typeface typeface, @Nullable Typeface italicTypeface) {
        this(textSize, typeface, null, italicTypeface, null);
    }

    public TerminalRenderer(int textSize, Typeface typeface, @Nullable Typeface boldTypeface,
                            @Nullable Typeface italicTypeface, @Nullable Typeface boldItalicTypeface) {
        mTextSize = textSize;
        mTypeface = typeface;
        mBoldTypeface = boldTypeface;
        mItalicTypeface = italicTypeface;
        mBoldItalicTypeface = boldItalicTypeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        if (boldTypeface != null) {
            mBoldPaint.setTypeface(boldTypeface);
            mBoldPaint.setAntiAlias(true);
            mBoldPaint.setTextSize(textSize);
        }

        if (italicTypeface != null) {
            mItalicPaint.setTypeface(italicTypeface);
            mItalicPaint.setAntiAlias(true);
            mItalicPaint.setTextSize(textSize);
        }

        if (boldItalicTypeface != null) {
            mBoldItalicPaint.setTypeface(boldItalicTypeface);
            mBoldItalicPaint.setAntiAlias(true);
            mBoldItalicPaint.setTextSize(textSize);
        }

        mUnderlinePaint.setAntiAlias(true);
        mUnderlinePaint.setStyle(Paint.Style.STROKE);
        mUnderlinePaint.setStrokeCap(Paint.Cap.ROUND);

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");
        mTextPaintState.capture(mTextPaint);
        if (boldTypeface != null) mBoldPaintState.capture(mBoldPaint);
        if (italicTypeface != null) mItalicPaintState.capture(mItalicPaint);
        if (boldItalicTypeface != null) mBoldItalicPaintState.capture(mBoldItalicPaint);

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }

        boolean asciiWidthsMatch = true;
        for (int i = 32; i < asciiMeasures.length; i++) {
            if (Math.abs(asciiMeasures[i] - mFontWidth) > 0.01f * mFontWidth) {
                asciiWidthsMatch = false;
                break;
            }
        }
        mAsciiWidthsMatchFontWidth = asciiWidthsMatch;
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalEmulator emulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        render(emulator, canvas, topRow, selectionY1, selectionY2, selectionX1, selectionX2, true, 0);
    }

    /**
     * Render the terminal plus up to {@code extraRows} of scrollback rows below the visible grid.
     * The extra rows fill the inset behind the extra keys toolbar so scrolled content still passes
     * under it; they are only drawn when the transcript has rows below the current viewport.
     */
    public final void render(TerminalEmulator emulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2,
                             boolean drawCursor, int extraRows) {
        final boolean reverseVideo = emulator.isReverseVideo();
        final int columns = emulator.mColumns;
        final int cursorCol = emulator.getCursorCol();
        final int cursorRow = emulator.getCursorRow();
        final boolean cursorVisible = drawCursor && emulator.shouldCursorBeVisible();
        final TerminalBuffer screen = emulator.getScreen();
        final int[] palette = emulator.mColors.mCurrentColors;
        final int cursorShape = emulator.getCursorStyle();
        final int firstRow = topRow;
        // Only rows that exist below the viewport may be drawn into the toolbar inset.
        final int allowedExtraRows = Math.max(0, Math.min(extraRows, -topRow));
        int endRow = firstRow + emulator.mRows + allowedExtraRows;

        // Partial invalidations (cursor blink and movement) only dirty a small rectangle. Skip the
        // rows outside it instead of repainting the whole grid, which is the common case when an
        // application is idle but its cursor keeps blinking.
        int startRow = firstRow;
        if (canvas.getClipBounds(mClipRect) && !mClipRect.isEmpty()) {
            final float spacing = mFontLineSpacing;
            final int firstVisibleRow = topRow
                + (int) Math.floor(mClipRect.top / spacing) - 1;
            final int lastVisibleRow = topRow
                + (int) Math.ceil(mClipRect.bottom / spacing) + 1;
            if (firstVisibleRow > startRow) startRow = firstVisibleRow;
            if (lastVisibleRow < endRow) endRow = lastVisibleRow;
        }
        if (startRow >= endRow) return;

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        for (int row = startRow; row < endRow; row++) {
            final float heightOffset = mFontLineSpacingAndAscent + (row - topRow + 1.f) * mFontLineSpacing;

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : columns;
            }

            TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            final char[] line = lineObject.mText;
            final int charsUsedInLine = lineObject.getSpaceUsed();
            final boolean rowHasBitmap = lineObject.mHasTerminalBitmap;

            // Trailing default-styled spaces have no visible background or text, so skip them.
            // With reverse video the default style still paints, so nothing can be skipped.
            int renderEnd = columns;
            if (!reverseVideo && !lineObject.hasNonOneWidthOrSurrogateChars()) {
                while (renderEnd > 0) {
                    final int column = renderEnd - 1;
                    if (line[column] != ' '
                        || !TextStyle.isDefaultStyle(lineObject.getStyle(column))
                        || cursorX == column
                        || (column >= selx1 && column <= selx2)) {
                        break;
                    }
                    renderEnd--;
                }
            }
            if (renderEnd == 0) continue;

            if (!rowHasBitmap && !lineObject.hasNonOneWidthOrSurrogateChars()) {
                // Every character is exactly one column wide and one char long here, so no wcwidth
                // or combining character handling is needed. This also covers single width non-ASCII
                // glyphs (box drawing, icons, accented letters) that are common in TUI layouts.
                // Only printable ASCII can skip measurement entirely; other glyphs use the cached
                // measured width and split runs when their width ratio changes, so a wide glyph
                // never scales the rest of the run with it.
                final boolean plainAsciiRow = mAsciiWidthsMatchFontWidth
                    && isPlainAscii(line, renderEnd);
                int runStart = 0;
                long runStyle = lineObject.getStyle(0);
                boolean runInsideCursor = cursorX == 0;
                boolean runInsideSelection = 0 >= selx1 && 0 <= selx2;
                int runUnderlineColor = lineObject.getUnderlineColor(0);
                float runMeasuredWidth = plainAsciiRow ? mFontWidth : getSingleWidthGlyphWidth(line, 0);
                float runWidthRatio = plainAsciiRow ? 1.f : runMeasuredWidth / mFontWidth;

                for (int column = 1; column < renderEnd; column++) {
                    final float measuredWidth;
                    final float widthRatio;
                    if (plainAsciiRow) {
                        measuredWidth = mFontWidth;
                        widthRatio = 1.f;
                    } else {
                        measuredWidth = getSingleWidthGlyphWidth(line, column);
                        widthRatio = measuredWidth / mFontWidth;
                    }
                    final long style = lineObject.getStyle(column);
                    final boolean insideCursor = cursorX == column;
                    final boolean insideSelection = column >= selx1 && column <= selx2;
                    final int underlineColor = lineObject.getUnderlineColor(column);
                    if (style != runStyle || insideCursor != runInsideCursor
                        || insideSelection != runInsideSelection
                        || underlineColor != runUnderlineColor
                        || Math.abs(widthRatio - runWidthRatio) > 0.01f) {
                        drawFastTextRun(canvas, line, palette, heightOffset, runStart, column,
                            runStyle, runInsideCursor, runInsideSelection, cursorShape, reverseVideo,
                            plainAsciiRow ? (column - runStart) * mFontWidth : runMeasuredWidth,
                            runUnderlineColor);
                        runStart = column;
                        runStyle = style;
                        runInsideCursor = insideCursor;
                        runInsideSelection = insideSelection;
                        runUnderlineColor = underlineColor;
                        runMeasuredWidth = measuredWidth;
                        runWidthRatio = widthRatio;
                    } else {
                        runMeasuredWidth += measuredWidth;
                    }
                }
                drawFastTextRun(canvas, line, palette, heightOffset, runStart, renderEnd,
                    runStyle, runInsideCursor, runInsideSelection, cursorShape, reverseVideo,
                    plainAsciiRow ? (renderEnd - runStart) * mFontWidth : runMeasuredWidth,
                    runUnderlineColor);
                continue;
            }

            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunUnderlineColor = 0;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            float lastRunWidthRatio = 0.f;
            int currentCharIndex = 0;
            float measuredWidthForRun = 0.f;

            for (int column = 0; column < renderEnd; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final long style = lineObject.getStyle(column);
                if (rowHasBitmap && TextStyle.isTerminalBitmap(style)) {
                    // Draw the whole contiguous bitmap span with a single drawBitmap() call
                    // instead of one per cell, which is costly for large images.
                    final int cellsDrawn = renderBitmapRow(canvas, screen, lineObject, style, column,
                        heightOffset - mFontLineSpacing, renderEnd);
                    column += cellsDrawn;
                    currentCharIndex += cellsDrawn;
                    measuredWidthForRun = 0.f;
                    lastRunStyle = 0;
                    lastRunInsideCursor = false;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunWidthRatio = 0.f;
                    lastRunUnderlineColor = 0;
                    continue;
                }
                final int codePointWcWidth = WcWidth.width(codePoint);
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;
                final int underlineColor = lineObject.getUnderlineColor(column);

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                final float measuredCodePointWidth = (codePoint < asciiMeasures.length)
                    ? asciiMeasures[codePoint]
                    : getMeasuredWidth(line, currentCharIndex, charsForCodePoint, codePoint);
                // The width the font actually uses for this code point relative to the cell grid.
                // A ratio other than 1 makes drawTextRun() scale the run to match wcwidth().
                final float widthRatio = (codePointWcWidth <= 0)
                    ? 1.f
                    : measuredCodePointWidth / (mFontWidth * codePointWcWidth);

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor
                    || insideSelection != lastRunInsideSelection
                    || underlineColor != lastRunUnderlineColor
                    || Math.abs(widthRatio - lastRunWidthRatio) > 0.01f) {
                    if (column == 0 || column == lastRunStartColumn) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = false;
                        if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                            invertCursorTextColor = true;
                        }
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection,
                            lastRunUnderlineColor);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunUnderlineColor = underlineColor;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunWidthRatio = widthRatio;
                }
                measuredWidthForRun += measuredCodePointWidth;
                column += codePointWcWidth;
                currentCharIndex += charsForCodePoint;
                while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                    // Eat combining chars so that they are treated as part of the last non-combining code point,
                    // instead of e.g. being considered inside the cursor in the next run.
                    currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                }
            }

            final int columnWidthSinceLastRun = renderEnd - lastRunStartColumn;
            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
            int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
            boolean invertCursorTextColor = false;
            if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                invertCursorTextColor = true;
            }
            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection,
                lastRunUnderlineColor);
        }
    }

    /** Whether a row prefix contains only printable ASCII, which the fast path can draw by column. */
    private static boolean isPlainAscii(char[] line, int length) {
        for (int i = 0; i < length; i++) {
            final char c = line[i];
            if (c < 32 || c >= 127) return false;
        }
        return true;
    }

    /** Draw a run of single width cells. */
    private void drawFastTextRun(Canvas canvas, char[] line, int[] palette, float heightOffset,
                                 int startColumn, int endColumn, long style, boolean insideCursor,
                                 boolean insideSelection, int cursorShape, boolean reverseVideo,
                                 float measuredWidth, int underlineColorValue) {
        final int runColumns = endColumn - startColumn;
        if (runColumns <= 0) return;
        final int cursorColor = insideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
        final boolean invertCursorTextColor = insideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
        drawTextRun(canvas, line, palette, heightOffset, startColumn, runColumns,
            startColumn, runColumns, measuredWidth, cursorColor, cursorShape, style,
            reverseVideo || invertCursorTextColor || insideSelection, underlineColorValue);
    }

    /** Width of a single cell glyph whose wcwidth is known to be exactly one. */
    private float getSingleWidthGlyphWidth(char[] text, int charIndex) {
        final char c = text[charIndex];
        return (c < asciiMeasures.length)
            ? asciiMeasures[c]
            : getMeasuredWidth(text, charIndex, 1, c);
    }

    /**
     * Get the width of a non-ASCII code point, caching the measured value because a new renderer is
     * created whenever the typeface or text size changes, so a width can never become stale.
     */
    private float getMeasuredWidth(char[] text, int charIndex, int charsForCodePoint, int codePoint) {
        final int cacheKey = codePoint + 1;
        int cacheIndex = (codePoint ^ (codePoint >>> 11)) & MEASURED_WIDTHS_CACHE_MASK;
        for (int i = 0; i < MEASURED_WIDTHS_CACHE_MAX_PROBES; i++, cacheIndex = (cacheIndex + 1) & MEASURED_WIDTHS_CACHE_MASK) {
            final int cachedKey = mMeasuredWidthsCacheKeys[cacheIndex];
            if (cachedKey == cacheKey) return mMeasuredWidthsCacheValues[cacheIndex];
            if (cachedKey == 0) {
                final float width = mTextPaint.measureText(text, charIndex, charsForCodePoint);
                mMeasuredWidthsCacheKeys[cacheIndex] = cacheKey;
                mMeasuredWidthsCacheValues[cacheIndex] = width;
                return width;
            }
        }

        // No free slot within the probe limit: measure without caching.
        return mTextPaint.measureText(text, charIndex, charsForCodePoint);
    }

    /**
     * Draw the contiguous cells of one {@link TerminalBitmap} row with a single
     * {@link Canvas#drawBitmap(Bitmap, Rect, RectF, Paint)} call.
     *
     * @return The number of cells drawn, at least {@code 1}.
     */
    private int renderBitmapRow(Canvas canvas, TerminalBuffer screen, TerminalRow lineObject,
                                long style, int column, float rowTop, int renderEnd) {
        final int bitmapNum = TextStyle.getTerminalBitmapNum(style);
        final TerminalBitmap record = screen.getTerminalBitmapRecord(bitmapNum);
        final Bitmap bitmap = record == null ? null : record.getBitmap();
        if (bitmap == null) return 1;

        final int cellWidth = record.getCellWidth();
        final int cellHeight = record.getCellHeight();
        if (cellWidth < 1 || cellHeight < 1) return 1;

        final int bitmapX = TextStyle.getTerminalBitmapX(style);
        final int bitmapY = TextStyle.getTerminalBitmapY(style);
        final int bitmapColumns = (bitmap.getWidth() + cellWidth - 1) / cellWidth;
        final int maxCells = Math.min(bitmapColumns - bitmapX, renderEnd - column);
        if (maxCells < 1) return 1;

        int cellsWide = 1;
        while (cellsWide < maxCells) {
            final long cellStyle = lineObject.getStyle(column + cellsWide);
            if (!TextStyle.isTerminalBitmap(cellStyle)
                || TextStyle.getTerminalBitmapNum(cellStyle) != bitmapNum
                || TextStyle.getTerminalBitmapX(cellStyle) != bitmapX + cellsWide
                || TextStyle.getTerminalBitmapY(cellStyle) != bitmapY) break;
            cellsWide++;
        }

        final float left = column * mFontWidth;
        mBitmapSrcRect.set(bitmapX * cellWidth, bitmapY * cellHeight,
            (bitmapX + cellsWide) * cellWidth, (bitmapY + 1) * cellHeight);
        mBitmapDestRect.set(left, rowTop, left + cellsWide * mFontWidth, rowTop + mFontLineSpacing);
        canvas.drawBitmap(bitmap, mBitmapSrcRect, mBitmapDestRect, null);
        return cellsWide;
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo, int underlineColorValue) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & (TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE)) != 0;
        final int underlineStyle = underline ? TextStyle.getUnderlineStyle(textStyle) : TextStyle.UNDERLINE_STYLE_NONE;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }

        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseVideoHere = reverseVideo ^ (effect & (TextStyle.CHARACTER_ATTRIBUTE_INVERSE)) != 0;
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        final float gridLeft = startColumn * mFontWidth;
        final float gridRight = gridLeft + runWidthColumns * mFontWidth;
        float left = gridLeft;
        float right = gridRight;

        selectPaint(bold, italic);

        // Compare the accumulated width against the expected run width in pixels. Dividing by the
        // font width per run is wasted work for the common case where the font is truly monospaced.
        final float expectedRunWidth = runWidthColumns * mFontWidth;
        boolean savedMatrix = false;
        if (!mSelectedDedicatedTypeface && mes > 0.f
            && Math.abs(mes - expectedRunWidth) > 0.01f * mFontWidth) {
            final float scale = expectedRunWidth / mes;
            canvas.save();
            canvas.scale(scale, 1.f);
            left /= scale;
            right /= scale;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            setPaintColor(mTextPaint, mTextPaintState, backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (cursor != 0) {
            setPaintColor(mTextPaint, mTextPaintState, cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.f;
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= (((right - left) * 3) / 4.f);
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            if (dim) {
                int red = (0xFF & (foreColor >> 16));
                int green = (0xFF & (foreColor >> 8));
                int blue = (0xFF & foreColor);
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3;
                green = green * 2 / 3;
                blue = blue * 2 / 3;
                foreColor = 0xFF000000 + (red << 16) + (green << 8) + blue;
            }

            setPaintState(mSelectedPaint, mSelectedPaintState, foreColor, mSelectedFakeBold,
                mSelectedSkewItalic, strikeThrough);

            if (mSelectedDedicatedTypeface) {
                drawGridText(canvas, mSelectedPaint, text, startCharIndex, runWidthChars,
                    startColumn, y - mFontLineSpacingAndAscent);
            } else {
                // The text alignment is the default Paint.Align.LEFT.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mSelectedPaint);
                } else {
                    canvas.drawText(text, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, mSelectedPaint);
                }
            }
        }

        if (savedMatrix) canvas.restore();

        // Kitty styled underlines are drawn after the text, in grid coordinates, so a run scaled
        // to match the cell grid keeps a constant line thickness.
        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            int underlineColor = foreColor;
            if ((underlineColorValue & 0xff000000) == 0xff000000) {
                underlineColor = underlineColorValue;
            } else if (underlineColorValue != 0) {
                // Indexed colors are tagged with 0x01000000, see TerminalBuffer#setCurrentUnderlineColor().
                final int underlineColorIndex = underlineColorValue & 0xffffff;
                if (underlineColorIndex < palette.length) underlineColor = palette[underlineColorIndex];
            }
            final int drawnStyle = underline ? underlineStyle : TextStyle.UNDERLINE_STYLE_NONE;
            if (drawnStyle != TextStyle.UNDERLINE_STYLE_NONE) {
                drawUnderline(canvas, drawnStyle, underlineColor, gridLeft, gridRight,
                    y - mFontLineSpacingAndAscent + mFontAscent, y, y - mFontLineSpacingAndAscent);
            }
        }
    }

    /**
     * Draw an underline shape below a run of text.
     *
     * @param rowTop    The top of the cell row.
     * @param rowBottom The bottom of the cell row.
     * @param baseline  The text baseline of the row.
     */
    private void drawUnderline(Canvas canvas, int underlineStyle, int color, float left, float right,
                               float rowTop, float rowBottom, float baseline) {
        if (right <= left) return;

        final float thickness = Math.max(1.f, mFontWidth / 10.f);
        float y = baseline + Math.max(1.5f, mTextSize * 0.08f);
        if (y > rowBottom - thickness) y = rowBottom - thickness;
        if (y < rowTop) y = rowTop;

        mUnderlinePaint.setColor(color);
        switch (underlineStyle) {
            case TextStyle.UNDERLINE_STYLE_DOUBLE: {
                mUnderlinePaint.setStyle(Paint.Style.STROKE);
                mUnderlinePaint.setStrokeWidth(thickness);
                canvas.drawLine(left, y, right, y, mUnderlinePaint);
                float secondY = y + thickness * 2f;
                if (secondY > rowBottom) secondY = rowBottom;
                canvas.drawLine(left, secondY, right, secondY, mUnderlinePaint);
                break;
            }
            case TextStyle.UNDERLINE_STYLE_CURLY: {
                final float amplitude = Math.max(1.f, mTextSize * 0.06f);
                final float wavelength = Math.max(4.f, mTextSize * 0.5f);
                mUnderlinePath.reset();
                mUnderlinePath.moveTo(left, y);
                boolean up = true;
                for (float x = left; x < right; ) {
                    final float nextX = Math.min(x + wavelength, right);
                    final float midX = (x + nextX) / 2f;
                    mUnderlinePath.quadTo(midX, up ? y - amplitude : y + amplitude, nextX, y);
                    x = nextX;
                    up = !up;
                }
                mUnderlinePaint.setStyle(Paint.Style.STROKE);
                mUnderlinePaint.setStrokeWidth(thickness);
                canvas.drawPath(mUnderlinePath, mUnderlinePaint);
                break;
            }
            case TextStyle.UNDERLINE_STYLE_DOTTED: {
                final float radius = Math.max(0.75f, thickness / 2f);
                final float step = radius * 3f;
                mUnderlinePaint.setStyle(Paint.Style.FILL);
                for (float x = left + radius; x <= right; x += step) {
                    canvas.drawCircle(x, y, radius, mUnderlinePaint);
                }
                break;
            }
            case TextStyle.UNDERLINE_STYLE_DASHED: {
                final float dash = Math.max(2.f, mTextSize * 0.25f);
                final float gap = Math.max(1.5f, dash * 0.6f);
                mUnderlinePaint.setStyle(Paint.Style.STROKE);
                mUnderlinePaint.setStrokeWidth(thickness);
                for (float x = left; x < right; x += dash + gap) {
                    canvas.drawLine(x, y, Math.min(x + dash, right), y, mUnderlinePaint);
                }
                break;
            }
            case TextStyle.UNDERLINE_STYLE_SINGLE:
            default:
                mUnderlinePaint.setStyle(Paint.Style.STROKE);
                mUnderlinePaint.setStrokeWidth(thickness);
                canvas.drawLine(left, y, right, y, mUnderlinePaint);
                break;
        }
    }

    /** Draw a glyph run with a dedicated typeface at its natural size, one code point per cell. */
    private void drawGridText(Canvas canvas, Paint paint, char[] text, int startCharIndex, int runWidthChars,
                              int startColumn, float baseline) {
        int end = startCharIndex + runWidthChars;
        int charIndex = startCharIndex;
        int column = startColumn;
        while (charIndex < end) {
            int codePoint = Character.codePointAt(text, charIndex, end);
            int charsForCodePoint = Character.charCount(codePoint);
            int runEnd = charIndex + charsForCodePoint;
            // Keep combining characters attached to their base code point.
            while (runEnd < end) {
                int next = Character.codePointAt(text, runEnd, end);
                if (WcWidth.width(next) > 0) break;
                runEnd += Character.charCount(next);
            }
            int width = WcWidth.width(codePoint);
            if (width <= 0) width = 1;
            float x = column * mFontWidth;
            int runChars = runEnd - charIndex;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                canvas.drawTextRun(text, charIndex, runChars, charIndex, runChars, x, baseline, false, paint);
            } else {
                canvas.drawText(text, charIndex, runEnd, x, baseline, paint);
            }
            column += width;
            charIndex = runEnd;
        }
    }

    /**
     * Draw the text of a single terminal cell in a solid color.
     *
     * This is used to keep the character under a block cursor readable while the cursor is drawn
     * in a separate layer.
     *
     * @return The number of columns used by the drawn code point, at least 1.
     */
    public int drawCellText(Canvas canvas, TerminalEmulator emulator, int topRow, int row, int column, int color) {
        TerminalBuffer screen = emulator.getScreen();
        TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
        char[] line = lineObject.mText;
        int charsUsed = lineObject.getSpaceUsed();

        int charIndex = 0;
        int currentColumn = 0;
        int width = 1;
        while (currentColumn <= column && charIndex < charsUsed) {
            char charAtIndex = line[charIndex];
            boolean highSurrogate = Character.isHighSurrogate(charAtIndex);
            int codePoint = highSurrogate && charIndex + 1 < charsUsed
                ? Character.toCodePoint(charAtIndex, line[charIndex + 1]) : charAtIndex;
            int codePointWidth = WcWidth.width(codePoint);
            if (codePointWidth <= 0) codePointWidth = 1;

            if (currentColumn == column) {
                width = codePointWidth;
                break;
            }

            currentColumn += codePointWidth;
            charIndex += highSurrogate ? 2 : 1;
        }

        if (charIndex >= charsUsed) return 1;

        int charsForCodePoint = Character.isHighSurrogate(line[charIndex]) ? 2 : 1;
        int runEnd = charIndex + charsForCodePoint;
        while (runEnd < charsUsed && WcWidth.width(line, runEnd) <= 0) {
            runEnd += Character.isHighSurrogate(line[runEnd]) ? 2 : 1;
        }
        int runChars = runEnd - charIndex;

        // Same baseline used by drawTextRun() in render(), which subtracts the line spacing
        // and ascent from the row top. Using the row top here drew the character lower.
        float baseline = (row - topRow + 1.f) * mFontLineSpacing;
        long style = lineObject.getStyle(column);
        int effect = TextStyle.decodeEffect(style);
        boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD
            | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        int underlineStyle = underline ? TextStyle.getUnderlineStyle(style) : TextStyle.UNDERLINE_STYLE_NONE;
        boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        selectPaint(bold, italic);

        setPaintState(mSelectedPaint, mSelectedPaintState, color, mSelectedFakeBold,
            mSelectedSkewItalic, strikeThrough);

        float x = column * mFontWidth;
        if (mSelectedDedicatedTypeface) {
            drawGridText(canvas, mSelectedPaint, line, charIndex, runChars, column, baseline);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            canvas.drawTextRun(line, charIndex, runChars, charIndex, runChars,
                x, baseline, false, mSelectedPaint);
        } else {
            canvas.drawText(line, charIndex, runEnd, x, baseline, mSelectedPaint);
        }

        if (underline) {
            final float rowTop = baseline + mFontAscent;
            drawUnderline(canvas, underlineStyle, color, x, x + width * mFontWidth,
                rowTop, rowTop + mFontLineSpacing, baseline);
        }

        return width;
    }

    /**
     * Pick the paint and derived effects for a text style. Dedicated bold and italic files win;
     * missing files fall back to synthesizing the effect on the closest available typeface.
     */
    private void selectPaint(boolean bold, boolean italic) {
        Paint paint = mTextPaint;
        PaintState state = mTextPaintState;
        boolean fakeBold = bold;
        boolean skewItalic = italic;

        if (bold && italic) {
            if (mBoldItalicTypeface != null) {
                paint = mBoldItalicPaint;
                state = mBoldItalicPaintState;
                fakeBold = false;
                skewItalic = false;
            } else if (mBoldTypeface != null) {
                paint = mBoldPaint;
                state = mBoldPaintState;
                fakeBold = false;
                skewItalic = true;
            } else if (mItalicTypeface != null) {
                paint = mItalicPaint;
                state = mItalicPaintState;
                fakeBold = true;
                skewItalic = false;
            } else {
                fakeBold = true;
                skewItalic = true;
            }
        } else if (bold) {
            if (mBoldTypeface != null) {
                paint = mBoldPaint;
                state = mBoldPaintState;
                fakeBold = false;
            }
        } else if (italic) {
            if (mItalicTypeface != null) {
                paint = mItalicPaint;
                state = mItalicPaintState;
                skewItalic = false;
            }
        }

        mSelectedPaint = paint;
        mSelectedPaintState = state;
        mSelectedFakeBold = fakeBold;
        mSelectedSkewItalic = skewItalic;
        mSelectedDedicatedTypeface = paint != mTextPaint;
    }

    /** Set the paint color only when it differs from the cached state. */
    private static void setPaintColor(Paint paint, PaintState state, int color) {
        if (state.color != color) {
            paint.setColor(color);
            state.color = color;
        }
    }

    /**
     * Apply the text effects and color to a paint, skipping native calls whose value already
     * matches the cached state. Adjacent runs commonly share effects and colors, so this removes
     * most of the per-run native paint traffic of styled text.
     */
    private static void setPaintState(Paint paint, PaintState state, int color, boolean bold,
                                      boolean skewItalic, boolean strikeThrough) {
        setPaintColor(paint, state, color);
        if (state.bold != bold) {
            paint.setFakeBoldText(bold);
            state.bold = bold;
        }
        if (state.skewItalic != skewItalic) {
            paint.setTextSkewX(skewItalic ? -0.35f : 0.f);
            state.skewItalic = skewItalic;
        }
        if (state.strikeThrough != strikeThrough) {
            paint.setStrikeThruText(strikeThrough);
            state.strikeThrough = strikeThrough;
        }
    }

    /** Text effects and color last applied to one {@link Paint}. */
    private static final class PaintState {
        boolean bold;
        boolean skewItalic;
        boolean strikeThrough;
        int color;

        void capture(Paint paint) {
            bold = paint.isFakeBoldText();
            skewItalic = paint.getTextSkewX() != 0.f;
            strikeThrough = paint.isStrikeThruText();
            color = paint.getColor();
        }
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }

    public int getFontLineSpacingAndAscent() {
        return mFontLineSpacingAndAscent;
    }
}
