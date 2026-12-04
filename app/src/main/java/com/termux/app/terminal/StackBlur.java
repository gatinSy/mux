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
        blur(pixels, width, height, Math.min(radius, 128));
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
    }

    private static void blur(int[] pixels, int width, int height, int radius) {
        int widthMinusOne = width - 1;
        int heightMinusOne = height - 1;
        int pixelCount = width * height;
        int div = radius + radius + 1;

        int[] red = new int[pixelCount];
        int[] green = new int[pixelCount];
        int[] blue = new int[pixelCount];
        int[] minimum = new int[Math.max(width, height)];

        int divSum = (div + 1) >> 1;
        divSum *= divSum;
        int[] divLookup = new int[256 * divSum];
        for (int i = 0; i < divLookup.length; i++) {
            divLookup[i] = i / divSum;
        }

        int yw = 0;
        int yi = 0;
        int[][] stack = new int[div][3];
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
