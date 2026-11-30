package android.util;

import java.nio.charset.StandardCharsets;

/**
 * Android Base64 的桌面实现。调用方按 android.util.Base64 的 flag 语义使用：
 * NO_WRAP 无换行、NO_PADDING 无尾随 '='、URL_SAFE 用 -_ 代替 +/。
 */
public final class Base64 {
    public static final int DEFAULT = 0;
    public static final int NO_PADDING = 1;
    public static final int NO_WRAP = 2;
    public static final int CRLF = 4;
    public static final int URL_SAFE = 8;

    private Base64() {}

    public static byte[] decode(String input, int flags) {
        String text = input == null ? "" : input.trim();
        if ((flags & URL_SAFE) != 0) {
            text = text.replace('-', '+').replace('_', '/');
        }
        // Android 的 decoder 容忍缺失补位与换行；这里补齐后再交给标准解码器。
        int pad = (4 - (text.length() % 4)) % 4;
        StringBuilder padded = new StringBuilder(text);
        for (int i = 0; i < pad; i++) padded.append('=');
        return java.util.Base64.getMimeDecoder().decode(padded.toString());
    }

    public static byte[] decode(byte[] input, int flags) {
        return decode(new String(input, StandardCharsets.US_ASCII), flags);
    }

    public static String encodeToString(byte[] input, int flags) {
        byte[] data = input == null ? new byte[0] : input;
        java.util.Base64.Encoder encoder = (flags & URL_SAFE) != 0
                ? java.util.Base64.getUrlEncoder() : java.util.Base64.getEncoder();
        if ((flags & NO_PADDING) != 0) encoder = encoder.withoutPadding();
        return encoder.encodeToString(data);
    }

    public static String encodeToString(byte[] input, int offset, int len, int flags) {
        byte[] slice = new byte[len];
        System.arraycopy(input, offset, slice, 0, len);
        return encodeToString(slice, flags);
    }
}