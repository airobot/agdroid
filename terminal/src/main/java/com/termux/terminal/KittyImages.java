/*
 * Added by the agdroid authors (2026), Apache License 2.0.
 */
package com.termux.terminal;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * Images of the kitty graphics protocol shown through Unicode placeholders, the way Claude Code draws them in agterm:
 * the program sends an image in APC {@code _G} commands, then writes U+10EEEE cells whose text color is the image id
 * and whose diacritics are the row and column in it. The cells scroll and clear like text; the renderer draws the
 * image where they are. Only direct transmission ({@code t=d}) can reach a phone, and only placeholder placements show.
 * <p>
 * The phone never answers a command: the Mac's terminal mirrors the same pane and answers for it, and a second answer
 * would reach the program as typed input.
 */
public final class KittyImages {

    public static final int PLACEHOLDER = 0x10EEEE;

    /** Base64 bytes kept for one command or one chunked upload; a larger image is dropped. */
    private static final int MAX_PAYLOAD = 32 << 20;
    /** Decoded pixels kept for all images; the least recently drawn go first. */
    private static final long MAX_BYTES = 96L << 20;
    /** A side longer than this is downsampled: the phone screen is never wider. */
    private static final int MAX_SIDE = 2048;

    /** One image and the grid of cells its placeholder placement spans (0 until a placement says). */
    public static final class Image {
        public final Bitmap bitmap;
        public int columns, rows;

        Image(Bitmap bitmap) {
            this.bitmap = bitmap;
        }
    }

    private final LinkedHashMap<Integer, Image> mImages = new LinkedHashMap<>(16, 0.75f, true);
    private long mBytes;

    private final ByteArrayOutputStream mApc = new ByteArrayOutputStream();
    private boolean mApcTooLong;

    private Map<String, String> mUploadKeys;
    private ByteArrayOutputStream mUpload;

    public synchronized Image get(int id) {
        return mImages.get(id);
    }

    public synchronized int size() {
        return mImages.size();
    }

    public synchronized void clear() {
        for (Image image : mImages.values()) image.bitmap.recycle();
        mImages.clear();
        mBytes = 0;
        mUpload = null;
        mUploadKeys = null;
    }

    void apcStart() {
        mApc.reset();
        mApcTooLong = false;
    }

    void apcByte(int b) {
        if (mApcTooLong) return;
        if (mApc.size() >= MAX_PAYLOAD) {
            mApcTooLong = true;
            return;
        }
        mApc.write(b);
    }

    void apcEnd() {
        byte[] apc = mApc.toByteArray();
        mApc.reset();
        if (mApcTooLong || apc.length == 0 || apc[0] != 'G') return;
        int semicolon = indexOf(apc, (byte) ';');
        Map<String, String> keys = keys(new String(apc, 1, (semicolon < 0 ? apc.length : semicolon) - 1, java.nio.charset.StandardCharsets.US_ASCII));
        int payload = semicolon < 0 ? apc.length : semicolon + 1;
        try {
            command(keys, apc, payload);
        } catch (RuntimeException | OutOfMemoryError e) {
            // a broken or oversized image must never take the terminal down
            mUpload = null;
            mUploadKeys = null;
        }
    }

    private void command(Map<String, String> keys, byte[] apc, int payload) {
        if (mUpload != null) {
            // a chunk after the first carries only m (and maybe q): the first chunk's keys describe the image
            mUpload.write(apc, payload, apc.length - payload);
            if (mUpload.size() > MAX_PAYLOAD) {
                mUpload = null;
                mUploadKeys = null;
                return;
            }
            if (!"1".equals(keys.get("m"))) {
                Map<String, String> first = mUploadKeys;
                byte[] data = mUpload.toByteArray();
                mUpload = null;
                mUploadKeys = null;
                transmit(first, data);
            }
            return;
        }
        String action = keys.containsKey("a") ? keys.get("a") : "t";
        switch (action) {
            case "t":
            case "T":
                if ("1".equals(keys.get("m"))) {
                    mUploadKeys = keys;
                    mUpload = new ByteArrayOutputStream();
                    mUpload.write(apc, payload, apc.length - payload);
                } else {
                    byte[] data = new byte[apc.length - payload];
                    System.arraycopy(apc, payload, data, 0, data.length);
                    transmit(keys, data);
                }
                break;
            case "p":
                place(keys);
                break;
            case "d":
                delete(keys);
                break;
            default:
                break;
        }
    }

    private void transmit(Map<String, String> keys, byte[] base64) {
        int id = number(keys, "i");
        String medium = keys.containsKey("t") ? keys.get("t") : "d";
        // a file or shared memory on the Mac is not readable from the phone
        if (id == 0 || !"d".equals(medium)) return;
        byte[] data = Base64.decode(base64, Base64.DEFAULT);
        if ("z".equals(keys.get("o"))) data = inflate(data);
        Bitmap bitmap = decode(keys, data);
        if (bitmap == null) return;
        Image image = new Image(bitmap);
        if ("T".equals(keys.get("a"))) {
            image.columns = number(keys, "c");
            image.rows = number(keys, "r");
        }
        put(id, image);
    }

    private static Bitmap decode(Map<String, String> keys, byte[] data) {
        int format = keys.containsKey("f") ? number(keys, "f") : 32;
        if (format == 100) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / options.inSampleSize > MAX_SIDE) options.inSampleSize *= 2;
            return BitmapFactory.decodeByteArray(data, 0, data.length, options);
        }
        if (format != 24 && format != 32) return null;
        int width = number(keys, "s"), height = number(keys, "v");
        int bytesPerPixel = format / 8;
        if (width <= 0 || height <= 0 || width > MAX_SIDE * 2 || height > MAX_SIDE * 2) return null;
        if ((long) width * height * bytesPerPixel > data.length) return null;
        int[] pixels = new int[width * height];
        for (int i = 0, p = 0; i < pixels.length; i++, p += bytesPerPixel) {
            int alpha = format == 32 ? data[p + 3] & 0xff : 0xff;
            pixels[i] = alpha << 24 | (data[p] & 0xff) << 16 | (data[p + 1] & 0xff) << 8 | (data[p + 2] & 0xff);
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    private static byte[] inflate(byte[] data) {
        Inflater inflater = new Inflater();
        inflater.setInput(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 4);
        byte[] buffer = new byte[64 << 10];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                out.write(buffer, 0, n);
                if (out.size() > MAX_BYTES) throw new IllegalArgumentException("image too large");
            }
        } catch (java.util.zip.DataFormatException e) {
            throw new IllegalArgumentException(e);
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }

    private synchronized void place(Map<String, String> keys) {
        Image image = mImages.get(number(keys, "i"));
        if (image == null) return;
        image.columns = number(keys, "c");
        image.rows = number(keys, "r");
    }

    private synchronized void delete(Map<String, String> keys) {
        String what = keys.containsKey("d") ? keys.get("d") : "a";
        if (what.equalsIgnoreCase("a")) {
            clear();
        } else if (what.equalsIgnoreCase("i")) {
            Image image = mImages.remove(number(keys, "i"));
            if (image != null) {
                mBytes -= image.bitmap.getAllocationByteCount();
                image.bitmap.recycle();
            }
        }
    }

    private synchronized void put(int id, Image image) {
        Image old = mImages.put(id, image);
        if (old != null) {
            mBytes -= old.bitmap.getAllocationByteCount();
            old.bitmap.recycle();
        }
        mBytes += image.bitmap.getAllocationByteCount();
        Iterator<Map.Entry<Integer, Image>> it = mImages.entrySet().iterator();
        while (mBytes > MAX_BYTES && it.hasNext()) {
            Map.Entry<Integer, Image> eldest = it.next();
            if (eldest.getKey() == id) continue;
            mBytes -= eldest.getValue().bitmap.getAllocationByteCount();
            eldest.getValue().bitmap.recycle();
            it.remove();
        }
    }

    private static Map<String, String> keys(String control) {
        Map<String, String> keys = new HashMap<>();
        for (String pair : control.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) keys.put(pair.substring(0, eq), pair.substring(eq + 1));
        }
        return keys;
    }

    private static int number(Map<String, String> keys, String key) {
        String value = keys.get(key);
        if (value == null) return 0;
        try {
            return (int) Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int indexOf(byte[] data, byte b) {
        for (int i = 0; i < data.length; i++) if (data[i] == b) return i;
        return -1;
    }

    /** The row or column a placeholder diacritic stands for, or -1 for any other character. */
    public static int diacritic(int codePoint) {
        Integer value = DIACRITIC_INDEX.get(codePoint);
        return value == null ? -1 : value;
    }

    /** Text with each placeholder cell as a blank, for copying: the private-use glyph and its diacritics mean nothing pasted. */
    public static String blankPlaceholders(String text) {
        if (text.indexOf('\uDBFB') < 0) return text;
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            i += Character.charCount(codePoint);
            if (codePoint == PLACEHOLDER) {
                out.append(' ');
                while (i < text.length() && diacritic(text.codePointAt(i)) >= 0) i += Character.charCount(text.codePointAt(i));
            } else {
                out.appendCodePoint(codePoint);
            }
        }
        return out.toString();
    }

    // the protocol's table of row and column diacritics (combining class 230 marks of UnicodeData 6.0.0, see kitty's
    // rowcolumn-diacritics.txt): the n-th code point stands for row or column n
    private static final int[] DIACRITICS = {
        0x0305, 0x030D, 0x030E, 0x0310, 0x0312, 0x033D, 0x033E, 0x033F, 0x0346, 0x034A, 0x034B, 0x034C,
        0x0350, 0x0351, 0x0352, 0x0357, 0x035B, 0x0363, 0x0364, 0x0365, 0x0366, 0x0367, 0x0368, 0x0369,
        0x036A, 0x036B, 0x036C, 0x036D, 0x036E, 0x036F, 0x0483, 0x0484, 0x0485, 0x0486, 0x0487, 0x0592,
        0x0593, 0x0594, 0x0595, 0x0597, 0x0598, 0x0599, 0x059C, 0x059D, 0x059E, 0x059F, 0x05A0, 0x05A1,
        0x05A8, 0x05A9, 0x05AB, 0x05AC, 0x05AF, 0x05C4, 0x0610, 0x0611, 0x0612, 0x0613, 0x0614, 0x0615,
        0x0616, 0x0617, 0x0657, 0x0658, 0x0659, 0x065A, 0x065B, 0x065D, 0x065E, 0x06D6, 0x06D7, 0x06D8,
        0x06D9, 0x06DA, 0x06DB, 0x06DC, 0x06DF, 0x06E0, 0x06E1, 0x06E2, 0x06E4, 0x06E7, 0x06E8, 0x06EB,
        0x06EC, 0x0730, 0x0732, 0x0733, 0x0735, 0x0736, 0x073A, 0x073D, 0x073F, 0x0740, 0x0741, 0x0743,
        0x0745, 0x0747, 0x0749, 0x074A, 0x07EB, 0x07EC, 0x07ED, 0x07EE, 0x07EF, 0x07F0, 0x07F1, 0x07F3,
        0x0816, 0x0817, 0x0818, 0x0819, 0x081B, 0x081C, 0x081D, 0x081E, 0x081F, 0x0820, 0x0821, 0x0822,
        0x0823, 0x0825, 0x0826, 0x0827, 0x0829, 0x082A, 0x082B, 0x082C, 0x082D, 0x0951, 0x0953, 0x0954,
        0x0F82, 0x0F83, 0x0F86, 0x0F87, 0x135D, 0x135E, 0x135F, 0x17DD, 0x193A, 0x1A17, 0x1A75, 0x1A76,
        0x1A77, 0x1A78, 0x1A79, 0x1A7A, 0x1A7B, 0x1A7C, 0x1B6B, 0x1B6D, 0x1B6E, 0x1B6F, 0x1B70, 0x1B71,
        0x1B72, 0x1B73, 0x1CD0, 0x1CD1, 0x1CD2, 0x1CDA, 0x1CDB, 0x1CE0, 0x1DC0, 0x1DC1, 0x1DC3, 0x1DC4,
        0x1DC5, 0x1DC6, 0x1DC7, 0x1DC8, 0x1DC9, 0x1DCB, 0x1DCC, 0x1DD1, 0x1DD2, 0x1DD3, 0x1DD4, 0x1DD5,
        0x1DD6, 0x1DD7, 0x1DD8, 0x1DD9, 0x1DDA, 0x1DDB, 0x1DDC, 0x1DDD, 0x1DDE, 0x1DDF, 0x1DE0, 0x1DE1,
        0x1DE2, 0x1DE3, 0x1DE4, 0x1DE5, 0x1DE6, 0x1DFE, 0x20D0, 0x20D1, 0x20D4, 0x20D5, 0x20D6, 0x20D7,
        0x20DB, 0x20DC, 0x20E1, 0x20E7, 0x20E9, 0x20F0, 0x2CEF, 0x2CF0, 0x2CF1, 0x2DE0, 0x2DE1, 0x2DE2,
        0x2DE3, 0x2DE4, 0x2DE5, 0x2DE6, 0x2DE7, 0x2DE8, 0x2DE9, 0x2DEA, 0x2DEB, 0x2DEC, 0x2DED, 0x2DEE,
        0x2DEF, 0x2DF0, 0x2DF1, 0x2DF2, 0x2DF3, 0x2DF4, 0x2DF5, 0x2DF6, 0x2DF7, 0x2DF8, 0x2DF9, 0x2DFA,
        0x2DFB, 0x2DFC, 0x2DFD, 0x2DFE, 0x2DFF, 0xA66F, 0xA67C, 0xA67D, 0xA6F0, 0xA6F1, 0xA8E0, 0xA8E1,
        0xA8E2, 0xA8E3, 0xA8E4, 0xA8E5, 0xA8E6, 0xA8E7, 0xA8E8, 0xA8E9, 0xA8EA, 0xA8EB, 0xA8EC, 0xA8ED,
        0xA8EE, 0xA8EF, 0xA8F0, 0xA8F1, 0xAAB0, 0xAAB2, 0xAAB3, 0xAAB7, 0xAAB8, 0xAABE, 0xAABF, 0xAAC1,
        0xFE20, 0xFE21, 0xFE22, 0xFE23, 0xFE24, 0xFE25, 0xFE26, 0x10A0F, 0x10A38, 0x1D185, 0x1D186, 0x1D187,
        0x1D188, 0x1D189, 0x1D1AA, 0x1D1AB, 0x1D1AC, 0x1D1AD, 0x1D242, 0x1D243, 0x1D244
    };

    private static final Map<Integer, Integer> DIACRITIC_INDEX = new HashMap<>();

    static {
        for (int i = 0; i < DIACRITICS.length; i++) DIACRITIC_INDEX.put(DIACRITICS[i], i);
    }
}
