package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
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
    /** Optional separate italic typeface, or {@code null} to skew the normal typeface. */
    @Nullable
    final Typeface mItalicTypeface;
    private final Paint mTextPaint = new Paint();
    private final Paint mItalicPaint = new Paint();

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

    public TerminalRenderer(int textSize, Typeface typeface) {
        this(textSize, typeface, null);
    }

    public TerminalRenderer(int textSize, Typeface typeface, @Nullable Typeface italicTypeface) {
        mTextSize = textSize;
        mTypeface = typeface;
        mItalicTypeface = italicTypeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        if (italicTypeface != null) {
            mItalicPaint.setTypeface(italicTypeface);
            mItalicPaint.setAntiAlias(true);
            mItalicPaint.setTextSize(textSize);
        }

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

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
        final int endRow = firstRow + emulator.mRows + allowedExtraRows;

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        for (int row = firstRow; row < endRow; row++) {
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

            if (!rowHasBitmap && !lineObject.hasNonOneWidthOrSurrogateChars()
                && mAsciiWidthsMatchFontWidth && isPlainAscii(line, renderEnd)) {
                // Fast path for rows of single width ASCII: characters map one to one to columns,
                // so no width lookup or text measurement is needed while splitting style runs.
                int runStart = 0;
                long runStyle = lineObject.getStyle(0);
                boolean runInsideCursor = cursorX == 0;
                boolean runInsideSelection = 0 >= selx1 && 0 <= selx2;

                for (int column = 1; column < renderEnd; column++) {
                    final long style = lineObject.getStyle(column);
                    final boolean insideCursor = cursorX == column;
                    final boolean insideSelection = column >= selx1 && column <= selx2;
                    if (style != runStyle || insideCursor != runInsideCursor || insideSelection != runInsideSelection) {
                        drawFastTextRun(canvas, line, palette, heightOffset, runStart, column,
                            runStyle, runInsideCursor, runInsideSelection, cursorShape, reverseVideo);
                        runStart = column;
                        runStyle = style;
                        runInsideCursor = insideCursor;
                        runInsideSelection = insideSelection;
                    }
                }
                drawFastTextRun(canvas, line, palette, heightOffset, runStart, renderEnd,
                    runStyle, runInsideCursor, runInsideSelection, cursorShape, reverseVideo);
                continue;
            }

            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            int currentCharIndex = 0;
            float measuredWidthForRun = 0.f;
            TerminalBitmap lastBitmap = null;
            int lastBitmapNum = -1;

            for (int column = 0; column < renderEnd; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final long style = lineObject.getStyle(column);
                if (rowHasBitmap && TextStyle.isTerminalBitmap(style)) {
                    final int bitmapNum = TextStyle.getTerminalBitmapNum(style);
                    if (bitmapNum != lastBitmapNum) {
                        lastBitmap = screen.getTerminalBitmapRecord(bitmapNum);
                        lastBitmapNum = bitmapNum;
                    }
                    if (lastBitmap != null) {
                        Bitmap bitmap = lastBitmap.getBitmap();
                        if (bitmap != null) {
                            final int bitmapX = TextStyle.getTerminalBitmapX(style);
                            final int bitmapY = TextStyle.getTerminalBitmapY(style);
                            final int cellWidth = lastBitmap.getCellWidth();
                            final int cellHeight = lastBitmap.getCellHeight();
                            mBitmapSrcRect.set(bitmapX * cellWidth, bitmapY * cellHeight,
                                (bitmapX + 1) * cellWidth, (bitmapY + 1) * cellHeight);
                            float left = column * mFontWidth;
                            float top = heightOffset - mFontLineSpacing;
                            mBitmapDestRect.set(left, top, left + mFontWidth, top + mFontLineSpacing);
                            canvas.drawBitmap(bitmap, mBitmapSrcRect, mBitmapDestRect, null);
                        }
                    }
                    column += 1;
                    measuredWidthForRun = 0.f;
                    lastRunStyle = 0;
                    lastRunInsideCursor = false;
                    lastRunStartColumn = column + 1;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = false;
                    currentCharIndex += charsForCodePoint;
                    continue;
                }
                final int codePointWcWidth = WcWidth.width(codePoint);
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                final float measuredCodePointWidth = (codePoint < asciiMeasures.length) ? asciiMeasures[codePoint] : mTextPaint.measureText(line,
                    currentCharIndex, charsForCodePoint);
                final boolean fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch) {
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
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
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
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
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

    /** Draw a run of single width ASCII cells. */
    private void drawFastTextRun(Canvas canvas, char[] line, int[] palette, float heightOffset,
                                 int startColumn, int endColumn, long style, boolean insideCursor,
                                 boolean insideSelection, int cursorShape, boolean reverseVideo) {
        final int runColumns = endColumn - startColumn;
        if (runColumns <= 0) return;
        final int cursorColor = insideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
        final boolean invertCursorTextColor = insideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
        // Measure once per run so drawTextRun can still scale a run whose glyph widths drift.
        final float measuredWidth = mTextPaint.measureText(line, startColumn, runColumns);
        drawTextRun(canvas, line, palette, heightOffset, startColumn, runColumns,
            startColumn, runColumns, measuredWidth, cursorColor, cursorShape, style,
            reverseVideo || invertCursorTextColor || insideSelection);
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & (TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE)) != 0;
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

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        final boolean useItalicTypeface = italic && mItalicTypeface != null;

        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        if (!useItalicTypeface && Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            mTextPaint.setColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (cursor != 0) {
            mTextPaint.setColor(cursor);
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

            final Paint paint = useItalicTypeface ? mItalicPaint : mTextPaint;
            paint.setFakeBoldText(bold);
            paint.setUnderlineText(underline);
            paint.setTextSkewX(useItalicTypeface ? 0.f : (italic ? -0.35f : 0.f));
            paint.setStrikeThruText(strikeThrough);
            paint.setColor(foreColor);

            if (useItalicTypeface) {
                drawItalicText(canvas, paint, text, startCharIndex, runWidthChars,
                    startColumn, y - mFontLineSpacingAndAscent);
            } else {
                // The text alignment is the default Paint.Align.LEFT.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, paint);
                } else {
                    canvas.drawText(text, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, paint);
                }
            }
        }

        if (savedMatrix) canvas.restore();
    }

    /** Draw a glyph run with an italic typeface at its natural size, one code point per cell. */
    private void drawItalicText(Canvas canvas, Paint paint, char[] text, int startCharIndex, int runWidthChars,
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
        boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        boolean useItalicTypeface = italic && mItalicTypeface != null;

        Paint paint = useItalicTypeface ? mItalicPaint : mTextPaint;
        paint.setFakeBoldText(bold);
        paint.setUnderlineText(underline);
        paint.setTextSkewX(useItalicTypeface ? 0.f : (italic ? -0.35f : 0.f));
        paint.setStrikeThruText(strikeThrough);
        paint.setColor(color);

        float x = column * mFontWidth;
        if (useItalicTypeface) {
            drawItalicText(canvas, paint, line, charIndex, runChars, column, baseline);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            canvas.drawTextRun(line, charIndex, runChars, charIndex, runChars,
                x, baseline, false, paint);
        } else {
            canvas.drawText(line, charIndex, runEnd, x, baseline, paint);
        }

        return width;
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
