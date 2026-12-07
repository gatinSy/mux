package com.termux.app.terminal;

import android.graphics.Bitmap;

/**
 * Stack blur implementation used as a fallback on Android versions without {@code RenderEffect}.
 *
 * The algorithm is linear in the number of pixels instead of scaling with the blur radius, so it is
 * only executed when the cached wallpaper frame needs to be regenerated.
 */
public final class StackBlur {

    private StackBlur() {
    }

    public static void blur(Bitmap bitmap, int radius) {
        if (radius < 1) return;

        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        blur(pixels, width, height, Math.min(radius, 128), null);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
    }

    /**
     * Reusable blur engine for animated content. The scratch buffers are kept between calls so
     * repeated blurring of the same size does not allocate.
     */
    public static final class Blurrer {
        private int[] mPixels;
        private int[] mRed;
        private int[] mGreen;
        private int[] mBlue;
        private int[] mMinimum;
        private int[] mDivLookup;
        private int[][] mStack;
        private int mDivSum;

        public void blur(Bitmap bitmap, int radius) {
            if (radius < 1) return;

            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            int pixelCount = width * height;
            int clampedRadius = Math.min(radius, 128);

            if (mPixels == null || mPixels.length < pixelCount) {
                mPixels = new int[pixelCount];
            }

            bitmap.getPixels(mPixels, 0, width, 0, 0, width, height);
            StackBlur.blur(mPixels, width, height, clampedRadius, this);
            bitmap.setPixels(mPixels, 0, width, 0, 0, width, height);
        }

        private void ensureScratch(int pixelCount, int width, int height, int radius) {
            if (mRed == null || mRed.length < pixelCount) {
                mRed = new int[pixelCount];
                mGreen = new int[pixelCount];
                mBlue = new int[pixelCount];
            }
            int minimumSize = Math.max(width, height);
            if (mMinimum == null || mMinimum.length < minimumSize) {
                mMinimum = new int[minimumSize];
            }
            int div = radius + radius + 1;
            if (mStack == null || mStack.length < div) {
                mStack = new int[div][3];
            }
            int divSum = (div + 1) >> 1;
            divSum *= divSum;
            int lookupSize = 256 * divSum;
            if (mDivLookup == null || mDivLookup.length < lookupSize) {
                mDivLookup = new int[lookupSize];
                for (int i = 0; i < lookupSize; i++) mDivLookup[i] = i / divSum;
            }
        }
    }

    private static void blur(int[] pixels, int width, int height, int radius, Blurrer scratch) {
        int widthMinusOne = width - 1;
        int heightMinusOne = height - 1;
        int pixelCount = width * height;
        int div = radius + radius + 1;

        int[] red;
        int[] green;
        int[] blue;
        int[] minimum;
        int[] divLookup;
        int[][] stack;

        int divSum = (div + 1) >> 1;
        divSum *= divSum;

        if (scratch != null) {
            scratch.ensureScratch(pixelCount, width, height, radius);
            red = scratch.mRed;
            green = scratch.mGreen;
            blue = scratch.mBlue;
            minimum = scratch.mMinimum;
            divLookup = scratch.mDivLookup;
            stack = scratch.mStack;
            if (scratch.mDivSum != divSum) {
                for (int i = 0; i < divLookup.length; i++) divLookup[i] = i / divSum;
                scratch.mDivSum = divSum;
            }
        } else {
            red = new int[pixelCount];
            green = new int[pixelCount];
            blue = new int[pixelCount];
            minimum = new int[Math.max(width, height)];
            divLookup = new int[256 * divSum];
            for (int i = 0; i < divLookup.length; i++) {
                divLookup[i] = i / divSum;
            }
            stack = new int[div][3];
        }

        int yw = 0;
        int yi = 0;
        int stackPointer;
        int stackStart;
        int[] sir;
        int radiusPlusOne = radius + 1;
        int redSum;
        int greenSum;
        int blueSum;
        int redOutSum;
        int greenOutSum;
        int blueOutSum;
        int redInSum;
        int greenInSum;
        int blueInSum;

        for (int y = 0; y < height; y++) {
            redInSum = greenInSum = blueInSum = redOutSum = greenOutSum = blueOutSum = redSum = greenSum = blueSum = 0;

            for (int i = -radius; i <= radius; i++) {
                int p = pixels[yi + Math.min(widthMinusOne, Math.max(i, 0))];
                sir = stack[i + radius];
                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = p & 0x0000ff;
                int rbs = radiusPlusOne - Math.abs(i);
                redSum += sir[0] * rbs;
                greenSum += sir[1] * rbs;
                blueSum += sir[2] * rbs;
                if (i > 0) {
                    redInSum += sir[0];
                    greenInSum += sir[1];
                    blueInSum += sir[2];
                } else {
                    redOutSum += sir[0];
                    greenOutSum += sir[1];
                    blueOutSum += sir[2];
                }
            }

            stackPointer = radius;

            for (int x = 0; x < width; x++) {
                red[yi] = divLookup[redSum];
                green[yi] = divLookup[greenSum];
                blue[yi] = divLookup[blueSum];

                redSum -= redOutSum;
                greenSum -= greenOutSum;
                blueSum -= blueOutSum;

                stackStart = stackPointer - radius + div;
                sir = stack[stackStart % div];
                redOutSum -= sir[0];
                greenOutSum -= sir[1];
                blueOutSum -= sir[2];

                if (y == 0) minimum[x] = Math.min(x + radius + 1, widthMinusOne);

                int p = pixels[yw + minimum[x]];
                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = p & 0x0000ff;

                redInSum += sir[0];
                greenInSum += sir[1];
                blueInSum += sir[2];

                redSum += redInSum;
                greenSum += greenInSum;
                blueSum += blueInSum;

                stackPointer = (stackPointer + 1) % div;
                sir = stack[stackPointer % div];

                redOutSum += sir[0];
                greenOutSum += sir[1];
                blueOutSum += sir[2];

                redInSum -= sir[0];
                greenInSum -= sir[1];
                blueInSum -= sir[2];

                yi++;
            }
            yw += width;
        }

        for (int x = 0; x < width; x++) {
            redInSum = greenInSum = blueInSum = redOutSum = greenOutSum = blueOutSum = redSum = greenSum = blueSum = 0;
            int yp = -radius * width;

            for (int i = -radius; i <= radius; i++) {
                int yi2 = Math.max(0, yp) + x;
                sir = stack[i + radius];
                sir[0] = red[yi2];
                sir[1] = green[yi2];
                sir[2] = blue[yi2];
                int rbs = radiusPlusOne - Math.abs(i);
                redSum += red[yi2] * rbs;
                greenSum += green[yi2] * rbs;
                blueSum += blue[yi2] * rbs;
                if (i > 0) {
                    redInSum += sir[0];
                    greenInSum += sir[1];
                    blueInSum += sir[2];
                } else {
                    redOutSum += sir[0];
                    greenOutSum += sir[1];
                    blueOutSum += sir[2];
                }
                if (i < heightMinusOne) yp += width;
            }

            yi = x;
            stackPointer = radius;

            for (int y = 0; y < height; y++) {
                pixels[yi] = (0xff000000 & pixels[yi]) | (divLookup[redSum] << 16) |
                    (divLookup[greenSum] << 8) | divLookup[blueSum];

                redSum -= redOutSum;
                greenSum -= greenOutSum;
                blueSum -= blueOutSum;

                stackStart = stackPointer - radius + div;
                sir = stack[stackStart % div];
                redOutSum -= sir[0];
                greenOutSum -= sir[1];
                blueOutSum -= sir[2];

                if (x == 0) minimum[y] = Math.min(y + radiusPlusOne, heightMinusOne) * width;

                int p = x + minimum[y];
                sir[0] = red[p];
                sir[1] = green[p];
                sir[2] = blue[p];

                redInSum += sir[0];
                greenInSum += sir[1];
                blueInSum += sir[2];

                redSum += redInSum;
                greenSum += greenInSum;
                blueSum += blueInSum;

                stackPointer = (stackPointer + 1) % div;
                sir = stack[stackPointer];

                redOutSum += sir[0];
                greenOutSum += sir[1];
                blueOutSum += sir[2];

                redInSum -= sir[0];
                greenInSum -= sir[1];
                blueInSum -= sir[2];

                yi += width;
            }
        }
    }

}
